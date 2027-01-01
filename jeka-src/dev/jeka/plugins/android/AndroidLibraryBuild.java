package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipOutputStream;

/**
 * The steps of an Android library build, around the Java compilation of the project: resource processing and
 * <code>R</code> class generation before, AAR packaging after.
 */
final class AndroidLibraryBuild {

    static final String R_SOURCES_DIR_NAME = "android-r";

    // Changed when the plugin generates different files from the same inputs, so that they are generated again
    static final String OUTPUT_FORMAT = "4";

    private static final String AAR_METADATA = """
            aarFormatVersion=1.0
            aarMetadataVersion=1.0
            minCompileSdk=1
            minCompileSdkExtension=0
            minAndroidGradlePluginVersion=1.0.0
            """;

    private final JkProject project;

    private final AndroidSettings settings;

    // Set before a publication: the AAR is then checked and compressed as for a release build
    private boolean publishing;

    AndroidLibraryBuild(JkProject project, AndroidSettings settings) {
        this.project = project;
        this.settings = settings;
    }

    // ----------------------------------- Layout -----------------------------------------------

    Path mainSourceSetDir() {
        return project.getBaseDir().resolve("src/main");
    }

    Path sourceManifest() {
        return mainSourceSetDir().resolve("AndroidManifest.xml");
    }

    Path resDir() {
        return mainSourceSetDir().resolve("res");
    }

    Path assetsDir() {
        return mainSourceSetDir().resolve("assets");
    }

    // The source set folders of the variant, the lowest priority first
    private List<Path> sourceSetDirs() {
        List<Path> result = settings.sourceSetDirs();
        return result.isEmpty() ? List.of(mainSourceSetDir()) : result;
    }

    private List<Path> overlayDirs(String subPath) {
        return sourceSetDirs().stream().skip(1).map(dir -> dir.resolve(subPath)).toList();
    }

    // The manifests of the flavors and of the build type, merged into the main one
    private List<Path> overlayManifests() {
        return overlayDirs("AndroidManifest.xml").stream().filter(Files::isRegularFile).toList();
    }

    // The resources of the variant: those of src/main, or those of all its source sets, merged
    Path variantResDir() {
        return overlayDirs("res").stream().anyMatch(AndroidLibraryBuild::hasFiles)
                ? workDir().resolve("merged-res") : resDir();
    }

    private Path variantAssetsDir() {
        return overlayDirs("assets").stream().anyMatch(AndroidLibraryBuild::hasFiles)
                ? workDir().resolve("merged-assets") : assetsDir();
    }

    Path consumerRules() {
        return project.getBaseDir().resolve("consumer-rules.pro");
    }

    Path workDir() {
        return project.getOutputDir().resolve("android");
    }

    Path processedManifest() {
        return workDir().resolve("AndroidManifest.xml");
    }

    // Resources generated from @android.resValues
    private Path generatedResDir() {
        return workDir().resolve("generated-res");
    }

    Path rTxt() {
        return workDir().resolve("R.txt");
    }

    Path aarPath() {
        return project.artifactLocator.getArtifactPath("", "aar");
    }

    /**
     * The jar of the R classes of the library and of its AAR dependencies, compiled against: not packed in the AAR.
     */
    Path rClassJar() {
        return workDir().resolve("r-classes.jar");
    }

    // ----------------------------------- R generation ------------------------------------------

    /**
     * Processes the manifest and resources, and generates the <code>R</code> classes of the library and of its
     * AAR dependencies. Skipped when the inputs are unchanged.
     */
    void generateRClasses(Path generatedSourceDir) {
        List<AarArchive> aars = AarDependencies.aarsOf(resolveCompileDependenciesWithoutRClasses());
        AarArchive.checkCompileSdk(aars, settings.compileSdk());
        Path androidJar = settings.androidJar();
        Path fingerprintFile = workDir().resolve("resources-fingerprint.txt");
        String fingerprint = resourcesFingerprint(aars, androidJar);
        if (fingerprint.equals(readQuietly(fingerprintFile)) && Files.isRegularFile(rTxt())
                && Files.isRegularFile(rClassJar())
                && (variantResDir().equals(resDir()) || Files.isDirectory(variantResDir()))) {
            JkLog.info("Android resources are up to date.");
            return;
        }
        AndroidFiles.deleteIfExists(fingerprintFile);
        JkPathTree.of(generatedSourceDir).createIfNotExists().deleteContent();
        AndroidFiles.createDirectories(workDir());

        AndroidManifests.processLibraryManifest(sourceManifest(), settings.namespace(), settings.minSdk(),
                processedManifest());
        if (!overlayManifests().isEmpty()) {
            SourceSetMerger.mergeManifests(processedManifest(), overlayManifests());
        }
        Path resDir = variantResDir();
        if (!resDir.equals(resDir())) {
            SourceSetMerger.mergeResources(sourceSetDirs().stream().map(dir -> dir.resolve("res")).toList(), resDir);
        }

        Aapt2 aapt2 = settings.aapt2();
        Path compiledRes = workDir().resolve("compiled-res.zip");
        AndroidFiles.deleteIfExists(compiledRes);
        boolean hasRes = hasFiles(resDir);
        if (hasRes) {
            aapt2.compileDir(resDir, compiledRes);
        }
        // Resources generated from @android.resValues, packed in the AAR with the others
        Path compiledGeneratedRes = workDir().resolve("compiled-generated-res.zip");
        AndroidFiles.deleteIfExists(compiledGeneratedRes);
        BuildConfigs.writeResValues(generatedResDir(), settings.resValues());
        boolean hasGeneratedRes = hasFiles(generatedResDir());
        if (hasGeneratedRes) {
            aapt2.compileDir(generatedResDir(), compiledGeneratedRes);
        }

        // Symbols of the library only: references to other libraries are not checked by --merge-only
        List<String> linkArgs = new ArrayList<>(List.of("--static-lib", "--merge-only",
                "-I", androidJar.toString(),
                "--manifest", processedManifest().toString(),
                "--auto-add-overlay", "--non-final-ids",
                "--output-text-symbols", rTxt().toString(),
                "-o", workDir().resolve("resources.ap_").toString()));
        List<Path> compiledResources = new ArrayList<>();
        if (hasRes) {
            compiledResources.add(compiledRes);
        }
        if (hasGeneratedRes) {
            compiledResources.add(compiledGeneratedRes);
        }
        compiledResources.forEach(compiled -> linkArgs.addAll(List.of("-R", compiled.toString())));
        if (parsesResources()) {
            // As the Android Gradle plugin in debug builds: the symbols read from the files, without aapt2 link
            ResourceSymbols.read(List.of(resDir, generatedResDir())).writeRTxt(rTxt());
        } else {
            aapt2.link(linkArgs);
        }

        // Checks that the references to resources of the dependencies resolve. Skipped by default in debug builds:
        // the link of the app fails on an unresolved reference anyway.
        if (hasRes && verifyResources()) {
            verifyResources(aapt2, androidJar, aars, compiledResources);
        }

        // Transitive R class: R.txt, packed in the AAR, and the R class declare the resources of the dependencies too,
        // so that the R class of this library generated in the app declares them as well
        if (settings.transitiveRClass()) {
            writeTransitiveSymbols(rTxt(), aars.stream()
                    .filter(aar -> !settings.namespace().equals(aar.packageName()))
                    .map(AarArchive::rTxt)
                    .filter(Files::isRegularFile)
                    .toList());
        }
        RClassWriter ownWriter = new RClassWriter();
        ownWriter.addSymbols(rTxt());
        Map<String, byte[]> classFiles = new LinkedHashMap<>(ownWriter.classFiles(settings.namespace()));

        // R classes of the AAR dependencies, to compile against: generated once for all the modules (RClassCache)
        Map<String, List<Path>> rTxtsByPackage = new LinkedHashMap<>();
        for (AarArchive aar : aars) {
            String packageName = aar.packageName();
            if (packageName == null || packageName.equals(settings.namespace()) || !Files.isRegularFile(aar.rTxt())) {
                continue;
            }
            rTxtsByPackage.computeIfAbsent(packageName, k -> new ArrayList<>()).add(aar.rTxt());
        }
        rTxtsByPackage.forEach((packageName, rTxts) -> classFiles.putAll(RClassCache.classFiles(packageName, rTxts)));
        RClassWriter.writeJar(rClassJar(), classFiles);
        JkLog.info("R classes generated for %s and %s AAR dependencies.", settings.namespace(), rTxtsByPackage.size());
        writeQuietly(fingerprintFile, fingerprint);
    }

    // Appends the symbols of the dependencies to the R.txt file, each symbol once
    static void writeTransitiveSymbols(Path rTxt, List<Path> dependencyRTxts) {
        Map<String, String> lines = new LinkedHashMap<>();
        List<Path> files = new ArrayList<>();
        files.add(rTxt);
        files.addAll(dependencyRTxts);
        try {
            for (Path file : files) {
                for (String line : Files.readAllLines(file)) {
                    String[] parts = line.trim().split(" ", 4);
                    if (parts.length == 4) {
                        lines.putIfAbsent(parts[1] + " " + parts[2], line.trim());
                    }
                }
            }
            Files.write(rTxt, lines.values());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The compile dependencies, without the jar of the R classes that this step generates: missing in a build from
     * scratch, it would make JeKa resolve all the dependencies again instead of reading its cache.
     */
    private List<Path> resolveCompileDependenciesWithoutRClasses() {
        return project.dependencyResolver.resolveFiles("compile",
                project.compilation.dependencies.get().minus(rClassJar().toAbsolutePath().normalize()));
    }

    private boolean verifyResources() {
        return publishing || settings.verifyResources();
    }

    /**
     * Whether the R.txt of the library is read from its resource files rather than linked by aapt2: when the
     * resources are not verified, as in debug builds. -Djeka.android.parseResources=false links them.
     */
    private boolean parsesResources() {
        return !verifyResources() && !"false".equals(System.getProperty("jeka.android.parseResources"));
    }

    private boolean fastCompression() {
        return !publishing && settings.fastCompression();
    }

    // Written next to the AAR when it was built for publication: resources verified, default compression
    private Path publishableMarker() {
        return workDir().resolve("aar-publishable.txt");
    }

    /**
     * Makes the AAR published as for a release build: verifies the resources and creates it again with the default
     * compression, unless it was built so. An AAR not created yet will be built so.
     */
    void prepareForPublication() {
        publishing = true;
        Path aar = aarPath();
        if (!Files.isRegularFile(aar) || aar.toString().equals(readQuietly(publishableMarker()))) {
            return;
        }
        JkLog.info("Verifies the resources and compresses the AAR for the publication.");
        Path compiledRes = workDir().resolve("compiled-res.zip");
        if (Files.isRegularFile(compiledRes)) {
            List<Path> compiledResources = new ArrayList<>(List.of(compiledRes));
            Path compiledGeneratedRes = workDir().resolve("compiled-generated-res.zip");
            if (Files.isRegularFile(compiledGeneratedRes)) {
                compiledResources.add(compiledGeneratedRes);
            }
            List<AarArchive> aars = AarDependencies.aarsOf(project.compilation.resolveDependenciesAsFiles());
            verifyResources(settings.aapt2(), settings.androidJar(), aars, compiledResources);
        }
        createAar(aar);
    }

    private void verifyResources(Aapt2 aapt2, Path androidJar, List<AarArchive> aars, List<Path> compiledResources) {
        List<String> args = new ArrayList<>(List.of("--static-lib",
                "-I", androidJar.toString(),
                "--manifest", processedManifest().toString(),
                "--auto-add-overlay",
                "-o", workDir().resolve("resources-verify.ap_").toString()));
        for (AarArchive aar : aars) {
            if (aar.hasResources()) {
                args.addAll(List.of("-R", aar.compiledResources(aapt2).toString()));
            }
        }
        compiledResources.forEach(compiled -> args.addAll(List.of("-R", compiled.toString())));
        aapt2.link(args);
        AndroidFiles.deleteIfExists(workDir().resolve("resources-verify.ap_"));
    }

    private String resourcesFingerprint(List<AarArchive> aars, Path androidJar) {
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(AndroidLibraryBuild.OUTPUT_FORMAT).append('\n');
        sb.append("namespace=").append(settings.namespace()).append('\n');
        sb.append("minSdk=").append(settings.minSdk()).append('\n');
        sb.append("transitiveRClass=").append(settings.transitiveRClass()).append('\n');
        sb.append("verifyResources=").append(verifyResources()).append('\n');
        sb.append("parsesResources=").append(parsesResources()).append('\n');
        settings.resValues().forEach(value -> sb.append("resValue=").append(value).append('\n'));
        sb.append("android.jar=").append(androidJar).append('\n');
        sb.append("aapt2=").append(settings.aapt2().getVersion()).append('\n');
        sb.append("manifest=").append(Files.isRegularFile(sourceManifest())
                ? readQuietly(sourceManifest()) : "none").append('\n');
        for (Path dir : sourceSetDirs()) {
            sb.append("sourceSet=").append(dir).append('\n');
            sb.append("res=").append(hasFiles(dir.resolve("res"))
                    ? JkPathTree.of(dir.resolve("res")).checksum("SHA-256") : "none").append('\n');
            Path manifest = dir.resolve("AndroidManifest.xml");
            if (!dir.equals(mainSourceSetDir()) && Files.isRegularFile(manifest)) {
                sb.append("manifest=").append(readQuietly(manifest)).append('\n');
            }
        }
        aars.forEach(aar -> sb.append("aar=").append(aar.getDir().getFileName()).append('\n'));
        return sha256(sb.toString());
    }

    // ----------------------------------- Unit tests --------------------------------------------

    private static final List<String> COMPILED_RESOURCES = List.of("compiled-res.zip", "compiled-generated-res.zip");

    /**
     * Gives the resources and assets of the library, and of its AAR dependencies, to the local unit tests, as
     * 'includeAndroidResources' in Gradle: links them as for an app, writes the R classes with the ids of this link
     * among the test classes (they come first on the test classpath), and writes the
     * <i>com/android/tools/test_config.properties</i> file read by Robolectric. The link is skipped when its inputs are
     * those of the last one.
     */
    void writeTestConfig(Path testClassDir) {
        // Without tests, the R classes would make the test runner look for tests in the test classes
        if (!Files.isRegularFile(processedManifest())
                || !hasUnitTests(project)) {
            return;
        }
        Path testWorkDir = workDir().resolve("unit-tests");
        List<AarArchive> aars = AarDependencies.aarsOf(project.test.compilation.resolveDependenciesAsFiles());
        Path state = testWorkDir.resolve("state.txt");
        String inputs = testResourcesInputs(aars);
        Path classes = testWorkDir.resolve("classes");
        if (!inputs.equals(readQuietly(state))) {
            JkPathTree.of(testWorkDir).createIfNotExists().deleteContent();
            linkTestResources(aars, testWorkDir, classes);
            writeQuietly(state, inputs);
        }
        JkPathTree.of(classes).copyTo(testClassDir, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        Path file = testClassDir.resolve("com/android/tools/test_config.properties");
        AndroidFiles.createDirectories(file.getParent());
        // The comment makes JeKa run the tests again when the value of a resource changes: nothing else in the classpath does
        writeQuietly(file, "# inputs=" + inputs + "\n"
                + "android_resource_apk=" + escape(testWorkDir.resolve("resources.ap_")) + "\n"
                + "android_merged_manifest=" + escape(processedManifest()) + "\n"
                + "android_merged_assets=" + escape(testWorkDir.resolve("merged-assets")) + "\n"
                + "android_custom_package=" + settings.namespace() + "\n");
    }

    // What the resources, the assets and the R classes of the unit tests depend on. The name of the folder of an AAR tells
    // its content.
    private String testResourcesInputs(List<AarArchive> aars) {
        StringBuilder sb = new StringBuilder("format=1\n");
        sb.append("namespace=").append(settings.namespace()).append('\n');
        sb.append("androidJar=").append(settings.androidJar()).append('\n');
        sb.append("aapt2=").append(settings.aapt2().getVersion()).append('\n');
        sb.append("manifest=").append(readQuietly(processedManifest())).append('\n');
        for (String compiled : COMPILED_RESOURCES) {
            Path file = workDir().resolve(compiled);
            sb.append(compiled).append('=').append(Files.isRegularFile(file)
                    ? JkPathFile.of(file).checksum("SHA-256") : "none").append('\n');
        }
        for (Path dir : sourceSetDirs()) {
            Path assets = dir.resolve("assets");
            sb.append("assets=").append(hasFiles(assets) ? JkPathTree.of(assets).checksum("SHA-256") : "none").append('\n');
        }
        aars.forEach(aar -> sb.append("aar=").append(aar.getDir().getFileName()).append('\n'));
        return sha256(sb.toString());
    }

    private void linkTestResources(List<AarArchive> aars, Path testWorkDir, Path testClassDir) {
        // Assets of the AARs, then of the library: in the resource APK, where Robolectric reads them
        Path assets = testWorkDir.resolve("merged-assets");
        List<Path> assetDirs = new ArrayList<>();
        aars.forEach(aar -> assetDirs.add(aar.getDir().resolve("assets")));
        sourceSetDirs().forEach(dir -> assetDirs.add(dir.resolve("assets")));
        SourceSetMerger.mergeAssets(assetDirs, assets);

        Aapt2 aapt2 = settings.aapt2();
        Path resources = testWorkDir.resolve("resources.ap_");
        Path rTxt = testWorkDir.resolve("R.txt");
        List<String> args = new ArrayList<>(List.of("-I", settings.androidJar().toString(),
                "--manifest", processedManifest().toString(), "--auto-add-overlay", "--non-final-ids",
                "--output-text-symbols", rTxt.toString(), "-o", resources.toString()));
        if (hasFiles(assets)) {
            args.addAll(List.of("-A", assets.toString()));
        }
        for (AarArchive aar : aars) {
            if (aar.hasResources() && !settings.namespace().equals(aar.packageName())) {
                args.addAll(List.of("-R", aar.compiledResources(aapt2).toString()));
            }
        }
        // The resources of the library override those of its dependencies
        for (String compiled : COMPILED_RESOURCES) {
            if (Files.isRegularFile(workDir().resolve(compiled))) {
                args.addAll(List.of("-R", workDir().resolve(compiled).toString()));
            }
        }
        aapt2.link(args);

        // R classes with the ids of this link: the library, and its AARs
        Map<String, String> values = RClassWriter.readValues(rTxt);
        RClassWriter libraryWriter = new RClassWriter();
        libraryWriter.addSymbols(rTxt);
        libraryWriter.writeClasses(testClassDir, settings.namespace());
        Map<String, RClassWriter> writers = new LinkedHashMap<>();
        for (AarArchive aar : aars) {
            String packageName = aar.packageName();
            if (packageName == null || packageName.equals(settings.namespace())) {
                continue;
            }
            RClassWriter writer = writers.computeIfAbsent(packageName, k -> RClassWriter.withValuesOf(values));
            writer.addSymbols(Files.isRegularFile(aar.rTxt()) ? aar.rTxt() : rTxt);
        }
        writers.forEach((packageName, writer) -> writer.writeClasses(testClassDir, packageName));
    }

    // Properties file escaping of a path, as Windows backslashes
    private static String escape(Path path) {
        return path.toAbsolutePath().toString().replace("\\", "\\\\").replace(":", "\\:");
    }

    // ----------------------------------- AAR packaging -----------------------------------------

    /**
     * Creates the AAR from the compiled classes, the resources, the processed manifest and the symbols.
     */
    void createAar(Path target) {
        Path classDir = project.compilation.layout.resolveClassDir();
        Set<String> rPackagePaths = rPackagePaths();
        AndroidFiles.createDirectories(target.getParent());
        Path assets = variantAssetsDir();
        if (!assets.equals(assetsDir())) {
            SourceSetMerger.mergeAssets(sourceSetDirs().stream().map(dir -> dir.resolve("assets")).toList(), assets);
        }
        // Native libraries of the library, built with the NDK
        Map<String, List<Path>> nativeLibs = new NativeBuild(project.getBaseDir(), workDir())
                .build(settings.nativeOptions());
        boolean fast = fastCompression();

        // Skipped when the inputs are unchanged: the modules depending on this library see the same file
        Path fingerprintFile = workDir().resolve("aar-fingerprint.txt");
        String fingerprint = aarFingerprint(target, fast, classDir, assets, nativeLibs);
        if (Files.isRegularFile(target) && fingerprint.equals(readQuietly(fingerprintFile))) {
            JkLog.info("AAR is up to date: %s", target);
            return;
        }
        AndroidFiles.deleteIfExists(fingerprintFile);
        Path classesJar = workDir().resolve("classes.jar");
        AndroidFiles.deleteIfExists(publishableMarker());
        writeClassesJar(classDir, rPackagePaths, classesJar, fast);
        try (ZipOutputStream zip = Zips.open(target, fast)) {
            Zips.putFile(zip, "AndroidManifest.xml", processedManifest());
            Zips.putFile(zip, "classes.jar", classesJar);
            Zips.putFile(zip, "R.txt", rTxt());
            Zips.putBytes(zip, "META-INF/com/android/build/gradle/aar-metadata.properties",
                    AAR_METADATA.getBytes(StandardCharsets.UTF_8), true);
            Zips.putDir(zip, "res", variantResDir());
            Path generatedValues = generatedResDir().resolve("values/generated.xml");
            if (Files.isRegularFile(generatedValues)) {
                Zips.putFile(zip, "res/values/jeka-res-values.xml", generatedValues);
            }
            Zips.putDir(zip, "assets", assets);
            for (Map.Entry<String, List<Path>> entry : nativeLibs.entrySet()) {
                for (Path lib : entry.getValue()) {
                    Zips.putFile(zip, "jni/" + entry.getKey() + "/" + lib.getFileName(), lib);
                }
            }
            if (Files.isRegularFile(consumerRules())) {
                Zips.putFile(zip, "proguard.txt", consumerRules());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        AarArchive.deleteOutdatedExtractions(target);
        if (!fast && verifyResources()) {
            writeQuietly(publishableMarker(), target.toString());
        }
        writeQuietly(fingerprintFile, fingerprint);
        JkLog.info("AAR created at %s", target);
    }

    // The files packed in the AAR, by size and modification time, and how they are packed
    private String aarFingerprint(Path target, boolean fast, Path classDir, Path assets,
                                  Map<String, List<Path>> nativeLibs) {
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(OUTPUT_FORMAT).append('\n');
        sb.append("target=").append(target.toAbsolutePath()).append('\n');
        sb.append("fast=").append(fast).append('\n');
        sb.append("verifyResources=").append(verifyResources()).append('\n');
        sb.append("rPackages=").append(rPackagePaths()).append('\n');
        sb.append("classes=").append(stamps(classDir)).append('\n');
        sb.append("manifest=").append(stamps(processedManifest())).append('\n');
        sb.append("R.txt=").append(stamps(rTxt())).append('\n');
        sb.append("res=").append(stamps(variantResDir())).append('\n');
        sb.append("generated-res=").append(stamps(generatedResDir())).append('\n');
        sb.append("assets=").append(stamps(assets)).append('\n');
        nativeLibs.forEach((abi, libs) -> libs.forEach(lib -> sb.append("native=").append(abi).append('/')
                .append(stamps(lib)).append('\n')));
        sb.append("consumerRules=").append(stamps(consumerRules())).append('\n');
        return sha256(sb.toString());
    }

    // The relative path, size and modification time of the file, or of each file under the directory
    static String stamps(Path fileOrDir) {
        if (!Files.exists(fileOrDir)) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        try (Stream<Path> files = Files.walk(fileOrDir)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                sb.append(fileOrDir.relativize(file)).append('|').append(Files.size(file)).append('|')
                        .append(Files.getLastModifiedTime(file).toMillis()).append(';');
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sha256(sb.toString());
    }

    // The R classes are generated again by the consumers of the library: they must not be in the AAR. They are in
    // their own jar; those of the namespace are left out in case the sources hold one.
    private Set<String> rPackagePaths() {
        return Set.of(settings.namespace().replace('.', '/'));
    }

    static boolean isRClass(String relativePath, Set<String> rPackagePaths) {
        int slash = relativePath.lastIndexOf('/');
        String packagePath = slash < 0 ? "" : relativePath.substring(0, slash);
        String fileName = relativePath.substring(slash + 1);
        return rPackagePaths.contains(packagePath) && (fileName.equals("R.class") || fileName.startsWith("R$"));
    }

    private static void writeClassesJar(Path classDir, Set<String> rPackagePaths, Path target, boolean fast) {
        AndroidFiles.createDirectories(target.getParent());
        try (ZipOutputStream zip = Zips.open(target, fast)) {
            if (Files.isDirectory(classDir)) {
                for (Path file : Zips.sortedFiles(classDir)) {
                    String relativePath = Zips.relativePath(classDir, file);
                    if (!isRClass(relativePath, rPackagePaths)) {
                        Zips.putFile(zip, relativePath, file);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ----------------------------------- Utils -------------------------------------------------

    // The Kotlin sources are not always in the layout of the project
    static boolean hasUnitTests(JkProject project) {
        return project.test.compilation.layout.resolveSources().containFiles()
                || hasFiles(project.getBaseDir().resolve("src/test/kotlin"));
    }

    static boolean hasFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            return files.anyMatch(Files::isRegularFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String readQuietly(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    static void writeQuietly(Path file, String content) {
        try {
            Files.writeString(file, content);
        } catch (IOException e) {
            JkLog.verbose("Cannot write %s: %s", file, e.getMessage());
        }
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Settings of the build, read lazily from the KBean.
     */
    interface AndroidSettings {

        String namespace();

        int minSdk();

        String compileSdk();

        NativeBuild.Options nativeOptions();

        Path androidJar();

        Aapt2 aapt2();

        /**
         * The source set folders of the variant, the lowest priority first: src/main, then the flavors and the build
         * type.
         */
        List<Path> sourceSetDirs();

        /**
         * Whether the R class of the module also declares the resources of its dependencies, as with
         * 'android.nonTransitiveRClass=false' in Gradle.
         */
        default boolean transitiveRClass() {
            return false;
        }

        /**
         * Resources generated from @android.resValues, as 'string app_name=My app'.
         */
        default List<BuildConfigs.Field> resValues() {
            return List.of();
        }

        /**
         * Whether a library checks with aapt2 that its references to the resources of its dependencies resolve.
         */
        default boolean verifyResources() {
            return true;
        }

        /**
         * Whether the outputs (AAR, APK, bundle) are compressed with the fastest level, as for debug builds.
         */
        default boolean fastCompression() {
            return false;
        }
    }

}
