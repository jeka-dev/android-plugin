package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The steps of an Android application build, around the Java compilation of the project: manifest merging,
 * resource linking and <code>R</code> class generation before; dexing, APK packaging and signing after.
 * Also builds the Android App Bundle (AAB).
 */
final class AndroidAppBuild {

    static final String MANIFEST_MERGER_DEFAULT_VERSION = "32.5.3";

    static final String BUNDLETOOL_DEFAULT_VERSION = "1.18.3";

    private final JkProject project;

    private final AppSettings settings;

    AndroidAppBuild(JkProject project, AppSettings settings) {
        this.project = project;
        this.settings = settings;
    }

    // ----------------------------------- Layout -----------------------------------------------

    Path sourceManifest() {
        return project.getBaseDir().resolve("src/main/AndroidManifest.xml");
    }

    Path resDir() {
        return project.getBaseDir().resolve("src/main/res");
    }

    Path assetsDir() {
        return project.getBaseDir().resolve("src/main/assets");
    }

    Path workDir() {
        return project.getOutputDir().resolve("android");
    }

    Path mergedManifest() {
        return workDir().resolve("merged-manifest/AndroidManifest.xml");
    }

    // The main manifest with the package and absolute class names, before merging
    Path processedMainManifest() {
        return workDir().resolve("merged-manifest/main-AndroidManifest.xml");
    }

    Path apkPath() {
        return project.artifactLocator.getArtifactPath("", "apk");
    }

    Path bundlePath() {
        return project.artifactLocator.getArtifactPath("", "aab");
    }

    // The resources linked in binary format, against which the dynamic features link theirs
    Path binaryResources() {
        return linkedResources();
    }

    private Path linkedResources() {
        return workDir().resolve("resources.ap_");
    }

    private Path stableIds() {
        return workDir().resolve("resource-ids.txt");
    }

    private Path compiledRes() {
        return workDir().resolve("compiled-res.zip");
    }

    // The source set directories of the variant, from the lowest priority (main) to the highest (the variant)
    private List<Path> sourceSetDirs() {
        return settings.sourceSetDirs();
    }

    // The resource directories of the source sets, from the lowest priority to the highest
    private List<Path> resDirs() {
        return sourceSetDirs().stream().map(dir -> dir.resolve("res")).filter(AndroidLibraryBuild::hasFiles).toList();
    }

    private Path compiledRes(int index) {
        return index == 0 ? compiledRes() : workDir().resolve("compiled-res-" + index + ".zip");
    }

    // The manifests of the source sets other than main, from the highest priority to the lowest
    private List<Path> overlayManifests() {
        List<Path> result = new ArrayList<>();
        List<Path> dirs = sourceSetDirs();
        for (int i = dirs.size() - 1; i >= 1; i--) {
            Path manifest = dirs.get(i).resolve("AndroidManifest.xml");
            if (Files.isRegularFile(manifest)) {
                result.add(manifest);
            }
        }
        return result;
    }

    /**
     * The jar of the R classes of the app and of its AAR dependencies: compiled against, and dexed with the classes of
     * the app.
     */
    Path rClassJar() {
        return workDir().resolve("r-classes.jar");
    }

    // Resources generated from @android.resValues
    private Path generatedResDir() {
        return workDir().resolve("generated-res");
    }

    private Path compiledGeneratedRes() {
        return workDir().resolve("compiled-generated-res.zip");
    }

    // Keep rules for the classes referenced by the manifest and the resources, given by aapt2 to R8
    private Path aaptRules() {
        return workDir().resolve("aapt-rules.txt");
    }

    Path mappingFile() {
        return workDir().resolve("mapping.txt");
    }

    private boolean debuggable() {
        return settings.buildType().debuggable;
    }

    private boolean minify() {
        return settings.buildType().minify;
    }

    private boolean shrinkResources() {
        if (settings.buildType().shrinkResources && !minify()) {
            throw new IllegalStateException("@android." + settings.buildTypeName() + ".shrinkResources needs "
                    + "@android." + settings.buildTypeName() + ".minify=true: unused resources are found by R8.");
        }
        return settings.buildType().shrinkResources;
    }

    // ----------------------------------- Resources ---------------------------------------------

    /**
     * Merges the manifests, links the resources of the app and of its AAR dependencies, and generates the
     * <code>R</code> classes of the app and of its AAR dependencies. Skipped when the inputs are unchanged.
     */
    void generateResources(Path generatedSourceDir) {
        List<AarArchive> aars = aars();
        AarArchive.checkCompileSdk(aars, settings.compileSdk());
        Path androidJar = settings.androidJar();
        Path fingerprintFile = workDir().resolve("resources-fingerprint.txt");
        String fingerprint = resourcesFingerprint(aars, androidJar);
        if (fingerprint.equals(AndroidLibraryBuild.readQuietly(fingerprintFile))
                && Files.isRegularFile(linkedResources()) && Files.isRegularFile(rClassJar())) {
            JkLog.info("Android resources are up to date.");
            return;
        }
        AndroidFiles.deleteIfExists(fingerprintFile);
        JkPathTree.of(generatedSourceDir).createIfNotExists().deleteContent();
        AndroidFiles.createDirectories(workDir());

        mergeManifests(aars);

        Aapt2 aapt2 = settings.aapt2();
        deleteCompiledRes();
        List<Path> resDirs = resDirs();
        for (int i = 0; i < resDirs.size(); i++) {
            aapt2.compileDir(resDirs.get(i), compiledRes(i));
        }
        AndroidFiles.deleteIfExists(compiledGeneratedRes());
        BuildConfigs.writeResValues(generatedResDir(), settings.resValues());
        if (AndroidLibraryBuild.hasFiles(generatedResDir())) {
            aapt2.compileDir(generatedResDir(), compiledGeneratedRes());
        }
        List<String> args = linkArgs(aapt2, aars, androidJar);
        args.addAll(List.of(
                "--emit-ids", stableIds().toString(),
                "--output-text-symbols", workDir().resolve("R.txt").toString(),
                "--proguard", aaptRules().toString(),
                "--proguard-main-dex", workDir().resolve("aapt-main-dex-rules.txt").toString(),
                "-o", linkedResources().toString()));
        // AARs without symbol file get an R class of all the resources
        List<String> packagesWithoutSymbols = new ArrayList<>();
        Map<String, List<AarArchive>> aarsByPackage = new LinkedHashMap<>();
        for (AarArchive aar : aars) {
            String packageName = aar.packageName();
            if (packageName == null || packageName.equals(settings.namespace())) {
                continue;
            }
            if (Files.isRegularFile(aar.rTxt())) {
                aarsByPackage.computeIfAbsent(packageName, k -> new ArrayList<>()).add(aar);
            } else if (aar.hasResources()) {
                packagesWithoutSymbols.add(packageName);
            }
        }
        try {
            aapt2.link(args);
        } catch (IllegalStateException e) {
            String libraries = librariesWithUnresolvedReferences(e.getMessage());
            if (libraries.isEmpty()) {
                throw e;
            }
            throw new IllegalStateException(e.getMessage() + "\nThe AAR " + libraries + " refers to resources "
                    + "that none of its dependencies declares. Debug builds of libraries don't check it: build the "
                    + "library with -D@android.verifyResources=true to see these errors there.", e);
        }

        // R classes, written as class files. Non-final fields, as the Android Gradle plugin since 8.0: javac doesn't
        // inline them, so R8 sees the resources used by the code and its resource shrinker keeps them.
        // The R class of the app, and of the AARs without symbol file: all the resources
        Path appRTxt = workDir().resolve("R.txt");
        List<String> fullPackages = new ArrayList<>(List.of(settings.namespace()));
        fullPackages.addAll(packagesWithoutSymbols);
        Map<String, byte[]> classFiles = new LinkedHashMap<>();
        for (String packageName : fullPackages) {
            RClassWriter writer = new RClassWriter();
            writer.addSymbols(appRTxt);
            classFiles.putAll(writer.classFiles(packageName));
        }
        // R classes of the AARs: their own symbols, with the ids of the app
        Map<String, String> appValues = RClassWriter.readValues(appRTxt);
        aarsByPackage.forEach((packageName, packageAars) -> {
            RClassWriter writer = RClassWriter.withValuesOf(appValues);
            packageAars.forEach(aar -> writer.addSymbols(aar.rTxt()));
            classFiles.putAll(writer.classFiles(packageName));
        });
        RClassWriter.writeJar(rClassJar(), classFiles);
        JkLog.info("Resources linked for %s, with %s AAR dependencies.", settings.applicationId(), aars.size());
        AndroidLibraryBuild.writeQuietly(fingerprintFile, fingerprint);
    }

    private List<String> linkArgs(Aapt2 aapt2, List<AarArchive> aars, Path androidJar) {
        List<String> args = new ArrayList<>(List.of(
                "-I", androidJar.toString(),
                "--manifest", mergedManifest().toString(),
                "--auto-add-overlay"));
        if (debuggable()) {
            args.add("--debug-mode");
        }
        // Only the resources of these languages and densities, as resourceConfigurations in Gradle
        if (!settings.resourceConfigurations().isEmpty()) {
            args.addAll(List.of("-c", String.join(",", settings.resourceConfigurations())));
        }
        // Assets of the source sets, the highest priority first
        List<Path> dirs = new ArrayList<>(sourceSetDirs());
        Collections.reverse(dirs);
        for (Path dir : dirs) {
            if (Files.isDirectory(dir.resolve("assets"))) {
                args.addAll(List.of("-A", dir.resolve("assets").toString()));
            }
        }
        for (AarArchive aar : aars) {
            Path assets = aar.getDir().resolve("assets");
            if (Files.isDirectory(assets)) {
                args.addAll(List.of("-A", assets.toString()));
            }
        }
        // On the first use of an AAR only: the result is in the JeKa cache
        Tools.inParallel(aars.stream().filter(AarArchive::hasResources).toList(), aar -> aar.compiledResources(aapt2));
        // Later resources override earlier ones: the first dependencies of the classpath, then the app, win
        List<AarArchive> reversed = new ArrayList<>(aars);
        Collections.reverse(reversed);
        for (AarArchive aar : reversed) {
            if (aar.hasResources()) {
                args.addAll(List.of("-R", aar.compiledResources(aapt2).toString()));
            }
        }
        // The resources of the app override the generated values
        if (Files.isRegularFile(compiledGeneratedRes())) {
            args.addAll(List.of("-R", compiledGeneratedRes().toString()));
        }
        // Then the resources of the source sets, main first: later ones override earlier ones
        for (int i = 0; i < resDirs().size(); i++) {
            if (Files.isRegularFile(compiledRes(i))) {
                args.addAll(List.of("-R", compiledRes(i).toString()));
            }
        }
        return args;
    }

    private void deleteCompiledRes() {
        try (Stream<Path> files = Files.list(workDir())) {
            files.filter(path -> path.getFileName().toString().startsWith("compiled-res"))
                    .forEach(AndroidFiles::deleteIfExists);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void mergeManifests(List<AarArchive> aars) {
        Path mainManifest = workDir().resolve("merged-manifest/main-AndroidManifest.xml");
        AndroidManifests.processAppManifest(sourceManifest(), settings.namespace(), mainManifest);
        List<String> libManifests = aars.stream()
                .map(aar -> aar.getDir().resolve("AndroidManifest.xml"))
                .filter(Files::isRegularFile)
                .map(Path::toString)
                .toList();
        String applicationId = settings.applicationId();
        List<String> args = new ArrayList<>(List.of("--main", mainManifest.toString()));
        // Manifests of the variant, build type and flavors, processed as the main one
        List<String> overlays = new ArrayList<>();
        List<Path> overlayManifests = overlayManifests();
        for (int i = 0; i < overlayManifests.size(); i++) {
            Path processed = workDir().resolve("merged-manifest/overlay-" + i + "-AndroidManifest.xml");
            AndroidManifests.processOverlayManifest(overlayManifests.get(i), settings.namespace(), processed);
            overlays.add(processed.toString());
        }
        if (!overlays.isEmpty()) {
            args.addAll(List.of("--overlays", String.join(File.pathSeparator, overlays)));
        }
        if (!libManifests.isEmpty()) {
            args.addAll(List.of("--libs", String.join(File.pathSeparator, libManifests)));
        }
        args.addAll(List.of(
                // Also defines the ${applicationId} and ${packageName} placeholders
                "--property", "PACKAGE=" + applicationId,
                "--property", "MIN_SDK_VERSION=" + settings.minSdk(),
                "--property", "TARGET_SDK_VERSION=" + settings.targetSdk(),
                "--property", "VERSION_CODE=" + settings.versionCode(),
                "--property", "VERSION_NAME=" + settings.versionName()));
        if (extractNativeLibsFalse(settings.minSdk(), Stream.concat(Stream.of(sourceManifest()),
                overlayManifests.stream()).toList())) {
            args.addAll(List.of("--property", "EXTRACT_NATIVE_LIBS=false"));
        }
        args.addAll(List.of(
                "--remove-tools-declarations",
                "--log", "WARNING",
                "--out", mergedManifest().toString()));
        AndroidFiles.deleteIfExists(mergedManifest());
        String output = settings.tools().runJava(Tools.MANIFEST_MERGER + ":" + settings.manifestMergerVersion(),
                "com.android.manifmerger.Merger", args);
        if (!Files.isRegularFile(mergedManifest())) {
            throw new IllegalStateException("Manifest merging failed:\n" + output);
        }
    }

    // As the Android Gradle plugin: from API 23, the native libraries, stored uncompressed and aligned, are loaded
    // from the APK instead of extracted at install. Unless a manifest sets it.
    static boolean extractNativeLibsFalse(int minSdk, List<Path> manifests) {
        return minSdk >= 23 && manifests.stream()
                .filter(Files::isRegularFile)
                .noneMatch(manifest -> AndroidLibraryBuild.readQuietly(manifest).contains("extractNativeLibs"));
    }

    private String resourcesFingerprint(List<AarArchive> aars, Path androidJar) {
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(AndroidLibraryBuild.OUTPUT_FORMAT).append('\n');
        sb.append("namespace=").append(settings.namespace()).append('\n');
        sb.append("applicationId=").append(settings.applicationId()).append('\n');
        sb.append("minSdk=").append(settings.minSdk()).append('\n');
        sb.append("targetSdk=").append(settings.targetSdk()).append('\n');
        sb.append("versionCode=").append(settings.versionCode()).append('\n');
        sb.append("versionName=").append(settings.versionName()).append('\n');
        sb.append("android.jar=").append(androidJar).append('\n');
        sb.append("aapt2=").append(settings.aapt2().getVersion()).append('\n');
        sb.append("manifestMerger=").append(settings.manifestMergerVersion()).append('\n');
        sb.append("debuggable=").append(debuggable()).append('\n');
        sb.append("resourceConfigurations=").append(settings.resourceConfigurations()).append('\n');
        settings.resValues().forEach(value -> sb.append("resValue=").append(value).append('\n'));
        sb.append("manifest=").append(Files.isRegularFile(sourceManifest())
                ? AndroidLibraryBuild.readQuietly(sourceManifest()) : "none").append('\n');
        sb.append("variant=").append(settings.variantName()).append('\n');
        for (Path dir : sourceSetDirs()) {
            sb.append("sourceSet=").append(dir).append('\n');
            sb.append("res=").append(checksum(dir.resolve("res"))).append('\n');
            sb.append("assets=").append(checksum(dir.resolve("assets"))).append('\n');
            Path manifest = dir.resolve("AndroidManifest.xml");
            if (!dir.equals(sourceSetDirs().get(0)) && Files.isRegularFile(manifest)) {
                sb.append("manifest=").append(AndroidLibraryBuild.readQuietly(manifest)).append('\n');
            }
        }
        aars.forEach(aar -> sb.append("aar=").append(aar.getDir().getFileName()).append('\n'));
        return AndroidLibraryBuild.sha256(sb.toString());
    }

    private static String checksum(Path dir) {
        return AndroidLibraryBuild.hasFiles(dir) ? JkPathTree.of(dir).checksum("SHA-256") : "none";
    }

    // AARs of the runtime classpath: their resources, manifests and native libraries go in the app
    private List<AarArchive> aars() {
        return AarDependencies.aarsOf(runtimeClasspath());
    }

    private List<Path> runtimeClasspath() {
        return project.pack.resolveRuntimeDependenciesAsFiles();
    }

    // ----------------------------------- Unit tests --------------------------------------------

    /**
     * Writes the configuration read by Robolectric (com/android/tools/test_config.properties) in the specified
     * test class directory, as the Android Gradle plugin does with includeAndroidResources: the linked resources,
     * the merged manifest and the merged assets of the app.
     */
    void writeTestConfig(Path testClassDir) {
        // Without tests, this file would make the test runner look for tests in the test classes
        if (!Files.isRegularFile(linkedResources())
                || !AndroidLibraryBuild.hasUnitTests(project)) {
            return;
        }
        Path mergedAssets = workDir().resolve("merged-assets");
        if (Files.exists(mergedAssets)) {
            AndroidFiles.deleteQuietly(mergedAssets, false);
        }
        AndroidFiles.createDirectories(mergedAssets);
        List<Path> assetDirs = new ArrayList<>();
        aars().forEach(aar -> assetDirs.add(aar.getDir().resolve("assets")));
        sourceSetDirs().forEach(dir -> assetDirs.add(dir.resolve("assets")));
        for (Path dir : assetDirs) {
            if (Files.isDirectory(dir)) {
                JkPathTree.of(dir).copyTo(mergedAssets, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path file = testClassDir.resolve("com/android/tools/test_config.properties");
        AndroidFiles.createDirectories(file.getParent());
        // The comment makes JeKa run the tests again when the value of a resource changes: nothing else in the classpath does
        String content = "# inputs=" + AndroidLibraryBuild.sha256(JkPathFile.of(linkedResources()).checksum("SHA-256")
                        + JkPathTree.of(mergedAssets).checksum("SHA-256")
                        + AndroidLibraryBuild.readQuietly(mergedManifest())) + "\n"
                + "android_resource_apk=" + escape(linkedResources()) + "\n"
                + "android_merged_manifest=" + escape(mergedManifest()) + "\n"
                + "android_merged_assets=" + escape(mergedAssets) + "\n"
                + "android_custom_package=" + settings.namespace() + "\n";
        try {
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Properties file escaping of a path, as Windows backslashes
    private static String escape(Path path) {
        return path.toAbsolutePath().toString().replace("\\", "\\\\").replace(":", "\\:");
    }

    // ----------------------------------- Native code -------------------------------------------

    private Map<String, List<Path>> nativeLibs = Map.of();

    // Builds the native code of the app, if any
    private void buildNativeCode() {
        NativeBuild.Options options = settings.nativeOptions();
        nativeLibs = new NativeBuild(project.getBaseDir(), workDir()).build(options);
    }

    // ----------------------------------- Dex ---------------------------------------------------

    private List<Path> dexFiles = List.of();

    /**
     * Dexes the classes: with R8 if minified, shrinking the specified proto-format resources if not null,
     * with D8 otherwise.
     */
    private void dex(Path[] resourcesToShrink) {
        Path classesJar = workDir().resolve("classes.jar");
        Path classDir = project.compilation.layout.resolveClassDir();
        List<Path> jars = runtimeClasspath().stream()
                .filter(path -> path.getFileName().toString().endsWith(".jar"))
                .filter(Files::isRegularFile)
                .toList();
        Dexer dexer = settings.dexer();
        if (minify()) {
            writeClassesJar(classDir, rClassJar(), classesJar);
            dexFiles = dexer.shrink(classesJar, jars, proguardRules(jars), mappingFile(),
                    resourcesToShrink, workDir(), mainDexRules());
            JkLog.info("Code shrunk by R8. Mapping file: %s", mappingFile());
            return;
        }
        // The R classes, hundreds in a big app, are dexed apart and cached: they change only with the resources
        if (dexer.supportsStandaloneDex() && Files.isRegularFile(rClassJar())
                && !sharesClasses(classDir, rClassJar())) {
            writeClassesJar(classDir, null, classesJar);
            List<Path> result = new ArrayList<>(dexer.dex(classesJar, jars, debuggable(), workDir(),
                    mainDexRules()));
            // From API 21, the order of the dex files doesn't matter: no class is in two of them
            result.addAll(dexer.dexStandalone(rClassJar(), debuggable()));
            dexFiles = result;
            return;
        }
        writeClassesJar(classDir, rClassJar(), classesJar);
        dexFiles = dexer.dex(classesJar, jars, debuggable(), workDir(), mainDexRules());
    }

    // Whether a class of the project has the name of an R class: the project one wins, in the same dex
    static boolean sharesClasses(Path classDir, Path rClassJar) {
        if (!Files.isDirectory(classDir)) {
            return false;
        }
        try (ZipFile rClasses = new ZipFile(rClassJar.toFile())) {
            return rClasses.stream().anyMatch(entry -> Files.exists(classDir.resolve(entry.getName())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Below API 21, the classes needed at start must be in classes.dex (legacy multidex): those of the components
    // of the manifest, given by aapt2, and the default ones. Null from API 21, which loads all the dex files.
    private List<Path> mainDexRules() {
        if (settings.minSdk() >= 21) {
            return null;
        }
        List<Path> result = new ArrayList<>(List.of(ProguardRules.writeMainDexDefault(
                workDir().resolve("main-dex-rules.pro"))));
        Path aaptMainDexRules = workDir().resolve("aapt-main-dex-rules.txt");
        if (Files.isRegularFile(aaptMainDexRules)) {
            result.add(aaptMainDexRules);
        }
        return result;
    }

    // Default rules, rules of the app, of the AARs and of the jars, and those of aapt2
    private List<Path> proguardRules(List<Path> jars) {
        List<Path> result = new ArrayList<>();
        Path rulesDir = workDir().resolve("proguard");
        JkPathTree.of(rulesDir).createIfNotExists().deleteContent();
        result.add(ProguardRules.writeDefault(rulesDir.resolve("default-rules.pro")));
        for (String file : settings.buildType().proguardFiles == null ? new String[0]
                : settings.buildType().proguardFiles.trim().split("\\s+")) {
            Path rules = project.getBaseDir().resolve(file);
            if (!file.isEmpty() && Files.isRegularFile(rules)) {
                result.add(rules);
            }
        }
        for (AarArchive aar : aars()) {
            Path consumerRules = aar.getDir().resolve("proguard.txt");
            if (Files.isRegularFile(consumerRules)) {
                result.add(consumerRules);
            }
        }
        result.addAll(ProguardRules.extractFromJars(jars, rulesDir));
        if (Files.isRegularFile(aaptRules())) {
            result.add(aaptRules());
        }
        return result;
    }

    // The classes of the app and its R classes
    private static void writeClassesJar(Path classDir, Path rClassJar, Path target) {
        AndroidFiles.createDirectories(target.getParent());
        try (ZipOutputStream zip = Zips.open(target, true)) {
            Set<String> names = new HashSet<>();
            if (Files.isDirectory(classDir)) {
                for (Path file : Zips.sortedFiles(classDir)) {
                    String name = Zips.relativePath(classDir, file);
                    if (name.endsWith(".class")) {
                        Zips.putFile(zip, name, file);
                        names.add(name);
                    }
                }
            }
            if (rClassJar != null && Files.isRegularFile(rClassJar)) {
                try (ZipFile rClasses = new ZipFile(rClassJar.toFile())) {
                    for (ZipEntry entry : rClasses.stream().filter(e -> !e.isDirectory()).toList()) {
                        if (names.add(entry.getName())) {
                            try (InputStream in = rClasses.getInputStream(entry)) {
                                Zips.putBytes(zip, entry.getName(), in.readAllBytes(), true);
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Links the resources in proto format, as needed by bundles and by the resource shrinker of R8
    private Path linkProtoResources() {
        Path protoResources = workDir().resolve("resources-proto.ap_");
        List<String> args = linkArgs(settings.aapt2(), aars(), settings.androidJar());
        args.addAll(List.of("--proto-format", "--stable-ids", stableIds().toString(),
                "-o", protoResources.toString()));
        settings.aapt2().link(args);
        return protoResources;
    }

    // ----------------------------------- APK ---------------------------------------------------

    /**
     * Creates the APK, signed with the key of the build type if it has one, from the linked resources, the
     * compiled classes and the dependencies.
     */
    void createApk(Path target) {
        if (!Files.isRegularFile(linkedResources())) {
            throw new IllegalStateException("No linked resources found at " + linkedResources()
                    + ": compile the project first.");
        }
        Signing.SigningConfig signingConfig = settings.signingConfig();
        buildNativeCode();
        Path fingerprintFile = workDir().resolve("apk-fingerprint.txt");
        String fingerprint = apkFingerprint(target, signingConfig);
        if (Files.isRegularFile(target) && fingerprint.equals(AndroidLibraryBuild.readQuietly(fingerprintFile))) {
            JkLog.info("APK is up to date: %s", target);
            return;
        }
        AndroidFiles.deleteIfExists(fingerprintFile);
        Path resources = linkedResources();
        if (shrinkResources()) {
            Path proto = task("link-proto-resources", this::linkProtoResources);
            Path shrunkProto = workDir().resolve("resources-proto-shrunk.ap_");
            task("dex", () -> dex(new Path[] {proto, shrunkProto}));
            resources = workDir().resolve("resources-shrunk.ap_");
            AndroidFiles.deleteIfExists(resources);
            settings.aapt2().convertToBinary(shrunkProto, resources);
        } else {
            task("dex", () -> dex(null));
        }
        Path apkResources = resources;
        Path unsigned = signingConfig == null ? target : workDir().resolve("unsigned.apk");
        AndroidFiles.createDirectories(target.getParent());
        task("package-apk", () -> writeApk(unsigned, apkResources, null));
        if (signingConfig == null) {
            JkLog.warn("The APK is not signed: no keystore set for the %s build type. Set "
                    + "@android.%s.keystore, storePassword and keyAlias to sign it.", settings.buildTypeName(),
                    settings.buildTypeName());
        } else {
            task("sign-apk", () -> settings.signing().signApk(unsigned, target, signingConfig, settings.minSdk()));
            AndroidFiles.deleteIfExists(unsigned);
        }
        if (settings.abiSplits() || settings.densitySplits()) {
            task("split-apks", () -> createSplits(target, apkResources, signingConfig));
        }
        AndroidLibraryBuild.writeQuietly(fingerprintFile, fingerprint);
        JkLog.info("APK (%s%s) created at %s", settings.buildTypeName(), signingConfig == null ? ", unsigned" : "",
                target);
    }

    // An error in a file of an extracted AAR: <cache>/android/aars/<name>-<sha1 prefix>/res/...
    private static final java.util.regex.Pattern AAR_ERROR = java.util.regex.Pattern.compile(
            "[/\\\\]android[/\\\\]aars[/\\\\]([^/\\\\]+)-[0-9a-f]{12}[/\\\\].*error:.*not found");

    /**
     * The names of the extracted AARs holding the 'not found' errors of the specified aapt2 messages,
     * comma-separated. Empty if none.
     */
    static String librariesWithUnresolvedReferences(String messages) {
        if (messages == null) {
            return "";
        }
        Set<String> result = new LinkedHashSet<>();
        for (String line : messages.split("\\R")) {
            java.util.regex.Matcher matcher = AAR_ERROR.matcher(line);
            if (matcher.find()) {
                result.add(matcher.group(1));
            }
        }
        return String.join(", ", result);
    }

    static final List<String> DENSITIES = List.of("ldpi", "mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi");

    // Writes an APK with the specified resources, and the native libraries of all ABIs or of one only
    private void writeApk(Path target, Path resources, String abi) {
        try (ApkZipWriter zip = new ApkZipWriter(target, settings.fastCompression())) {
            copyEntries(resources, zip, name -> name);
            for (int i = 0; i < dexFiles.size(); i++) {
                zip.put(dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
            }
            addNativeLibs(zip, "lib", abi);
            addJavaResources(zip, "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The split APKs: one per ABI of the native libraries and/or per density, as app-arm64-v8a.apk,
     * app-xxhdpi.apk or app-xxhdpi-arm64-v8a.apk, next to the universal one.
     */
    List<Path> splitApkPaths() {
        List<Path> result = new ArrayList<>();
        for (String[] split : splits()) {
            result.add(splitPath(split[0], split[1]));
        }
        return result;
    }

    private List<String[]> splits() {
        List<String> densities = new ArrayList<>();
        if (settings.densitySplits()) {
            densities.addAll(DENSITIES);
        } else {
            densities.add(null);
        }
        List<String> abis = new ArrayList<>();
        if (settings.abiSplits()) {
            Set<String> withLibs = new TreeSet<>(nativeLibs.keySet());
            for (AarArchive aar : aars()) {
                Path jni = aar.getDir().resolve("jni");
                if (Files.isDirectory(jni)) {
                    try (Stream<Path> dirs = Files.list(jni)) {
                        dirs.filter(Files::isDirectory).forEach(dir -> withLibs.add(dir.getFileName().toString()));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }
            abis.addAll(withLibs);
        }
        if (abis.isEmpty()) {
            abis.add(null);
        }
        List<String[]> result = new ArrayList<>();
        for (String density : densities) {
            for (String abi : abis) {
                if (density != null || abi != null) {
                    result.add(new String[] {density, abi});
                }
            }
        }
        return result;
    }

    private Path splitPath(String density, String abi) {
        String name = apkPath().getFileName().toString().replaceFirst("\\.apk$", "");
        String suffix = (density == null ? "" : "-" + density) + (abi == null ? "" : "-" + abi);
        return apkPath().resolveSibling(name + suffix + ".apk");
    }

    private void createSplits(Path universal, Path universalResources, Signing.SigningConfig signingConfig) {
        Map<String, Path> densityResources = new HashMap<>();
        for (String[] split : splits()) {
            String density = split[0];
            String abi = split[1];
            Path resources = universalResources;
            if (density != null) {
                resources = densityResources.computeIfAbsent(density, this::linkForDensity);
            }
            Path target = splitPath(density, abi);
            Path unsigned = workDir().resolve("unsigned-split.apk");
            writeApk(signingConfig == null ? target : unsigned, resources, abi);
            if (signingConfig != null) {
                settings.signing().signApk(unsigned, target, signingConfig, settings.minSdk());
                AndroidFiles.deleteIfExists(unsigned);
            }
            JkLog.info("Split APK created at %s", target);
        }
    }

    // Links the resources keeping only the drawables of the closest density, with the ids of the universal APK
    private Path linkForDensity(String density) {
        Path target = workDir().resolve("resources-" + density + ".ap_");
        List<String> args = linkArgs(settings.aapt2(), aars(), settings.androidJar());
        args.addAll(List.of("--preferred-density", density, "--stable-ids", stableIds().toString(),
                "-o", target.toString()));
        settings.aapt2().link(args);
        return target;
    }

    // Everything the APK is made of: the classes, the linked resources, the dependencies and the build type
    private String apkFingerprint(Path target, Signing.SigningConfig signingConfig) {
        JkBuildTypeOptions buildType = settings.buildType();
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(AndroidLibraryBuild.OUTPUT_FORMAT).append('\n');
        sb.append("target=").append(target.toAbsolutePath()).append('\n');
        sb.append("buildType=").append(settings.buildTypeName()).append('\n');
        sb.append("debuggable=").append(buildType.debuggable).append('\n');
        sb.append("minify=").append(buildType.minify).append('\n');
        sb.append("shrinkResources=").append(buildType.shrinkResources).append('\n');
        sb.append("minSdk=").append(settings.minSdk()).append('\n');
        sb.append("splits=").append(settings.abiSplits()).append(',').append(settings.densitySplits()).append('\n');
        sb.append("packagingExcludes=").append(settings.packagingExcludes()).append('\n');
        sb.append("signing=").append(signingConfig == null ? "none" : signingConfig + "|"
                + fileStamp(signingConfig.keystore())).append('\n');
        sb.append("dexer=").append(settings.dexer().version()).append('\n');
        sb.append("desugaring=").append(settings.desugaring()).append('\n');
        sb.append("classes=").append(checksum(project.compilation.layout.resolveClassDir())).append('\n');
        sb.append("r-classes=").append(Files.isRegularFile(rClassJar())
                ? JkPathFile.of(rClassJar()).checksum("SHA-256") : "none").append('\n');
        sb.append("resources=").append(fileStamp(linkedResources())).append('\n');
        if (buildType.minify && buildType.proguardFiles != null) {
            for (String file : buildType.proguardFiles.trim().split("\\s+")) {
                sb.append("rules=").append(fileStamp(project.getBaseDir().resolve(file))).append('\n');
            }
        }
        runtimeClasspath().forEach(path -> sb.append("dep=").append(fileStamp(path)).append('\n'));
        nativeLibs.forEach((abi, libs) -> libs.forEach(lib -> sb.append("native=").append(abi).append('/')
                .append(fileStamp(lib)).append('\n')));
        return AndroidLibraryBuild.sha256(sb.toString());
    }

    private static String fileStamp(Path file) {
        try {
            return file + "|" + Files.size(file) + "|" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return file + "|missing";
        }
    }

    static String dexName(int index) {
        return index == 0 ? "classes.dex" : "classes" + (index + 1) + ".dex";
    }

    // Native libraries of the AAR dependencies (jni/<abi>/*.so), stored uncompressed to be loaded from the APK
    private void addNativeLibs(ApkZipWriter zip, String prefix) throws IOException {
        addNativeLibs(zip, prefix, null);
    }

    // The native libraries of all ABIs, or of the specified one only
    private void addNativeLibs(ApkZipWriter zip, String prefix, String onlyAbi) throws IOException {
        // Those of the project first: they win over those of the AARs
        for (Map.Entry<String, List<Path>> entry : nativeLibs.entrySet()) {
            if (onlyAbi != null && !onlyAbi.equals(entry.getKey())) {
                continue;
            }
            for (Path lib : entry.getValue()) {
                zip.put(prefix + "/" + entry.getKey() + "/" + lib.getFileName(), Files.readAllBytes(lib), false);
            }
        }
        for (AarArchive aar : aars()) {
            Path jni = aar.getDir().resolve("jni");
            if (!Files.isDirectory(jni)) {
                continue;
            }
            for (Path file : Zips.sortedFiles(jni)) {
                String relativePath = Zips.relativePath(jni, file);
                if (onlyAbi == null || relativePath.startsWith(onlyAbi + "/")) {
                    zip.put(prefix + "/" + relativePath, Files.readAllBytes(file), false);
                }
            }
        }
    }

    // Non-class files of the project and of the dependency jars, as Kotlin metadata or service files
    private void addJavaResources(ApkZipWriter zip, String prefix) throws IOException {
        Predicate<String> filter = javaResourceFilter(settings.packagingExcludes());
        Path classDir = project.compilation.layout.resolveClassDir();
        if (Files.isDirectory(classDir)) {
            for (Path file : Zips.sortedFiles(classDir)) {
                String name = Zips.relativePath(classDir, file);
                if (filter.test(name)) {
                    zip.put(prefix + name, Files.readAllBytes(file), true);
                }
            }
        }
        for (Path jar : runtimeClasspath()) {
            if (!jar.getFileName().toString().endsWith(".jar") || !Files.isRegularFile(jar)) {
                continue;
            }
            try (ZipFile zipFile = new ZipFile(jar.toFile())) {
                for (ZipEntry entry : javaResources(zipFile, filter)) {
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        zip.put(prefix + entry.getName(), in.readAllBytes(), true);
                    }
                }
            }
        }
    }

    // The entries of a jar going in the APK, sorted: none for the Kotlin multiplatform metadata of a root artifact,
    // which Gradle doesn't put on the Android classpath
    static List<? extends ZipEntry> javaResources(ZipFile jar, Predicate<String> filter) {
        if (jar.getEntry(KOTLIN_MULTIPLATFORM_METADATA) != null) {
            return List.of();
        }
        return jar.stream()
                .filter(entry -> !entry.isDirectory() && filter.test(entry.getName()))
                .sorted(Comparator.comparing(ZipEntry::getName))
                .toList();
    }

    // The files that the Android Gradle plugin leaves out of the APK by default
    private static final List<String> DEFAULT_EXCLUDES = List.of(
            "/META-INF/LICENSE", "/META-INF/LICENSE.txt", "/META-INF/MANIFEST.MF", "/META-INF/**/MANIFEST.MF",
            "/META-INF/NOTICE", "/META-INF/NOTICE.txt", "/META-INF/*.DSA", "/META-INF/*.EC", "/META-INF/*.SF",
            "/META-INF/*.RSA", "/META-INF/maven/**", "/META-INF/proguard/*", "/META-INF/com.android.tools/**",
            "/META-INF/*.kotlin_module", "/NOTICE", "/NOTICE.txt", "/LICENSE.txt", "/LICENSE",
            "**/.svn/**", "**/CVS/**", "**/SCCS/**", "**/.*/**", "**/.*", "**/*~", "**/thumbs.db",
            "**/picasa.ini", "**/about.html", "**/package.html", "**/overview.html", "**/protobuf.meta",
            "**/_*", "**/_*/**", "**/*.kotlin_metadata");

    private static final Predicate<String> DEFAULT_FILTER = javaResourceFilter(List.of());

    // Kotlin multiplatform metadata of a root artifact: Gradle doesn't put these jars on the Android classpath
    static final String KOTLIN_MULTIPLATFORM_METADATA = "META-INF/kotlin-project-structure-metadata.json";

    static boolean isJavaResource(String name) {
        return DEFAULT_FILTER.test(name);
    }

    /**
     * Tells the non-class files going in the APK: those not matching the default excludes of the Android Gradle
     * plugin nor the given ones. The patterns are globs on the path in the APK, from its root ('/' prefix optional),
     * where '*' doesn't cross directories and '**' does, as in packaging.resources.excludes of Gradle.
     */
    static Predicate<String> javaResourceFilter(List<String> excludes) {
        List<Pattern> patterns = Stream.concat(DEFAULT_EXCLUDES.stream(), excludes.stream())
                .map(AndroidAppBuild::globRegex)
                .toList();
        return name -> !name.endsWith(".class") && !name.endsWith("/")
                && patterns.stream().noneMatch(pattern -> pattern.matcher("/" + name).matches());
    }

    // A glob on the path from the root of the APK, as '/META-INF/*.kotlin_module' or '**/.*'
    static Pattern globRegex(String glob) {
        String path = glob.startsWith("/") || glob.startsWith("**") ? glob : "/" + glob;
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (path.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 2;
            } else if (path.startsWith("**", i)) {
                regex.append(".*");
                i++;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }

    // Copies the entries of a zip produced by aapt2, keeping the uncompressed ones (as resources.arsc) uncompressed
    private static void copyEntries(Path source, ApkZipWriter zip, UnaryOperator<String> renamer)
            throws IOException {
        try (ZipFile zipFile = new ZipFile(source.toFile())) {
            List<? extends ZipEntry> entries = zipFile.stream().filter(entry -> !entry.isDirectory()).toList();
            for (ZipEntry entry : entries) {
                String name = renamer.apply(entry.getName());
                if (name == null) {
                    continue;
                }
                try (InputStream in = zipFile.getInputStream(entry)) {
                    zip.put(name, in.readAllBytes(), entry.getMethod() != ZipEntry.STORED);
                }
            }
        }
    }

    private static void task(String name, Runnable runnable) {
        task(name, () -> {
            runnable.run();
            return null;
        });
    }

    private static <T> T task(String name, Supplier<T> supplier) {
        JkLog.startTask(name);
        try {
            return supplier.get();
        } finally {
            JkLog.endTask();
        }
    }

    // ----------------------------------- Bundle ------------------------------------------------

    /**
     * Creates the Android App Bundle (AAB), signed with the key of the build type if it has one.
     * The project must be compiled.
     */
    void createBundle(Path target) {
        if (!Files.isRegularFile(stableIds())) {
            throw new IllegalStateException("No linked resources found in " + workDir()
                    + ": compile the project first.");
        }
        buildNativeCode();
        Path protoResources = task("link-proto-resources", this::linkProtoResources);
        if (shrinkResources()) {
            Path shrunkProto = workDir().resolve("resources-proto-shrunk.ap_");
            task("dex", () -> dex(new Path[] {protoResources, shrunkProto}));
            createBundle(target, shrunkProto);
        } else {
            task("dex", () -> dex(null));
            createBundle(target, protoResources);
        }
    }

    private void createBundle(Path target, Path protoResources) {
        Path module = workDir().resolve("base.zip");
        try (ApkZipWriter zip = new ApkZipWriter(module, settings.fastCompression())) {
            copyEntries(protoResources, zip, AndroidAppBuild::bundleEntryName);
            for (int i = 0; i < dexFiles.size(); i++) {
                zip.put("dex/" + dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
            }
            addNativeLibs(zip, "lib");
            addJavaResources(zip, "root/");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        AndroidFiles.createDirectories(target.getParent());
        AndroidFiles.deleteIfExists(target);
        // The dynamic feature modules, named after their split
        List<String> modules = new ArrayList<>(List.of(module.toString()));
        Path featuresDir = workDir().resolve("feature-modules");
        for (Map.Entry<String, Path> feature : settings.featureModules().entrySet()) {
            Path copy = featuresDir.resolve(feature.getKey() + ".zip");
            AndroidFiles.createDirectories(featuresDir);
            try {
                Files.copy(feature.getValue(), copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            modules.add(copy.toString());
        }
        settings.tools().runJava(Tools.BUNDLETOOL + ":" + settings.bundletoolVersion(),
                "com.android.tools.build.bundletool.BundleToolMain",
                List.of("build-bundle", "--modules=" + String.join(",", modules), "--output=" + target));
        Signing.SigningConfig signingConfig = settings.signingConfig();
        if (signingConfig == null) {
            JkLog.warn("The bundle is not signed: no keystore set for the %s build type.", settings.buildTypeName());
        } else {
            Signing.signBundle(target, signingConfig);
        }
        AndroidFiles.deleteIfExists(module);
        JkLog.info("Bundle (%s%s) created at %s", settings.buildTypeName(), signingConfig == null ? ", unsigned" : "",
                target);
    }

    // Layout of a bundle module: manifest/, res/, assets/, resources.pb at the root
    static String bundleEntryName(String apkEntryName) {
        if (apkEntryName.equals("AndroidManifest.xml")) {
            return "manifest/AndroidManifest.xml";
        }
        return apkEntryName;
    }

    // ----------------------------------- Device ------------------------------------------------

    /**
     * Returns the activity started by the launcher, read in the merged manifest.
     */
    String launcherActivity() {
        if (!Files.isRegularFile(mergedManifest())) {
            throw new IllegalStateException("No merged manifest found at " + mergedManifest()
                    + ": build the app first with 'jeka project: pack'.");
        }
        String activity = AndroidManifests.launcherActivity(mergedManifest());
        if (activity == null) {
            throw new IllegalStateException("No launcher activity found in " + sourceManifest() + ": declare an "
                    + "activity with an intent-filter holding the action android.intent.action.MAIN and the "
                    + "category android.intent.category.LAUNCHER.");
        }
        return activity;
    }

    /**
     * Settings of the build, read lazily from the KBean.
     */
    interface AppSettings extends AndroidLibraryBuild.AndroidSettings {

        String applicationId();

        int targetSdk();

        /**
         * The resource configurations to keep, as 'en', 'fr' or 'xxhdpi', or empty to keep them all.
         */
        default List<String> resourceConfigurations() {
            return List.of();
        }

        int versionCode();

        String versionName();

        /**
         * Globs of the files left out of the APK, besides the default excludes of the Android Gradle plugin.
         */
        default List<String> packagingExcludes() {
            return List.of();
        }

        String manifestMergerVersion();

        String bundletoolVersion();

        Tools tools();

        Dexer dexer();

        Signing signing();

        String buildTypeName();

        JkBuildTypeOptions buildType();

        /**
         * The key signing the APK and the bundle, or null to leave them unsigned.
         */
        Signing.SigningConfig signingConfig();

        List<BuildConfigs.Field> resValues();

        /**
         * The source set directories of the variant, from the lowest priority (src/main) to the highest.
         */

        String variantName();

        /**
         * The version of desugar_jdk_libs, or null without core library desugaring.
         */
        String desugaring();

        NativeBuild.Options nativeOptions();

        /**
         * The modules of the dynamic features, built, by split name.
         */
        Map<String, Path> featureModules();

        boolean abiSplits();

        boolean densitySplits();
    }

}
