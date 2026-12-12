package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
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

    // Debug builds only, until build types are supported (https://github.com/jeka-dev/android-plugin/issues/4)
    private static final boolean DEBUG = true;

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

    Path apkPath() {
        return project.artifactLocator.getArtifactPath("", "apk");
    }

    Path bundlePath() {
        return project.artifactLocator.getArtifactPath("", "aab");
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

    // ----------------------------------- Resources ---------------------------------------------

    /**
     * Merges the manifests, links the resources of the app and of its AAR dependencies, and generates the
     * <code>R</code> classes of the app and of its AAR dependencies. Skipped when the inputs are unchanged.
     */
    void generateResources(Path generatedSourceDir) {
        List<AarArchive> aars = aars();
        Path androidJar = settings.androidJar();
        Path fingerprintFile = workDir().resolve("resources-fingerprint.txt");
        String fingerprint = resourcesFingerprint(aars, androidJar);
        if (fingerprint.equals(AndroidLibraryBuild.readQuietly(fingerprintFile))
                && Files.isRegularFile(linkedResources()) && Files.isDirectory(generatedSourceDir)) {
            JkLog.info("Android resources are up to date.");
            return;
        }
        JkUtilsPath.deleteIfExists(fingerprintFile);
        JkPathTree.of(generatedSourceDir).createIfNotExist().deleteContent();
        JkUtilsPath.createDirectories(workDir());

        mergeManifests(aars);

        Aapt2 aapt2 = settings.aapt2();
        JkUtilsPath.deleteIfExists(compiledRes());
        if (AndroidLibraryBuild.hasFiles(resDir())) {
            aapt2.compileDir(resDir(), compiledRes());
        }
        List<String> args = linkArgs(aapt2, aars, androidJar);
        args.addAll(List.of("--java", generatedSourceDir.toString(),
                "--custom-package", settings.namespace(),
                "--emit-ids", stableIds().toString(),
                "--output-text-symbols", workDir().resolve("R.txt").toString(),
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
        if (!packagesWithoutSymbols.isEmpty()) {
            args.addAll(List.of("--extra-packages", String.join(":", packagesWithoutSymbols)));
        }
        aapt2.link(args);

        // R classes of the AARs: their own symbols, with the ids of the app
        Map<String, String> appValues = RClassWriter.readValues(workDir().resolve("R.txt"));
        aarsByPackage.forEach((packageName, packageAars) -> {
            RClassWriter writer = RClassWriter.withValuesOf(appValues);
            packageAars.forEach(aar -> writer.addSymbols(aar.rTxt()));
            writer.write(generatedSourceDir, packageName);
        });
        JkLog.info("Resources linked for %s, with %s AAR dependencies.", settings.applicationId(), aars.size());
        AndroidLibraryBuild.writeQuietly(fingerprintFile, fingerprint);
    }

    private List<String> linkArgs(Aapt2 aapt2, List<AarArchive> aars, Path androidJar) {
        List<String> args = new ArrayList<>(List.of(
                "-I", androidJar.toString(),
                "--manifest", mergedManifest().toString(),
                "--auto-add-overlay"));
        if (DEBUG) {
            args.add("--debug-mode");
        }
        if (Files.isDirectory(assetsDir())) {
            args.addAll(List.of("-A", assetsDir().toString()));
        }
        for (AarArchive aar : aars) {
            Path assets = aar.getDir().resolve("assets");
            if (Files.isDirectory(assets)) {
                args.addAll(List.of("-A", assets.toString()));
            }
        }
        // Later resources override earlier ones: the first dependencies of the classpath, then the app, win
        List<AarArchive> reversed = new ArrayList<>(aars);
        Collections.reverse(reversed);
        for (AarArchive aar : reversed) {
            if (aar.hasResources()) {
                args.addAll(List.of("-R", aar.compiledResources(aapt2).toString()));
            }
        }
        if (Files.isRegularFile(compiledRes())) {
            args.addAll(List.of("-R", compiledRes().toString()));
        }
        return args;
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
        if (!libManifests.isEmpty()) {
            args.addAll(List.of("--libs", String.join(File.pathSeparator, libManifests)));
        }
        args.addAll(List.of(
                // Also defines the ${applicationId} and ${packageName} placeholders
                "--property", "PACKAGE=" + applicationId,
                "--property", "MIN_SDK_VERSION=" + settings.minSdk(),
                "--property", "TARGET_SDK_VERSION=" + settings.targetSdk(),
                "--property", "VERSION_CODE=" + settings.versionCode(),
                "--property", "VERSION_NAME=" + settings.versionName(),
                "--remove-tools-declarations",
                "--log", "WARNING",
                "--out", mergedManifest().toString()));
        JkUtilsPath.deleteIfExists(mergedManifest());
        String output = settings.tools().runJava(Tools.MANIFEST_MERGER + ":" + settings.manifestMergerVersion(),
                "com.android.manifmerger.Merger", args);
        if (!Files.isRegularFile(mergedManifest())) {
            throw new IllegalStateException("Manifest merging failed:\n" + output);
        }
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
        sb.append("manifest=").append(Files.isRegularFile(sourceManifest())
                ? AndroidLibraryBuild.readQuietly(sourceManifest()) : "none").append('\n');
        sb.append("res=").append(checksum(resDir())).append('\n');
        sb.append("assets=").append(checksum(assetsDir())).append('\n');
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

    // ----------------------------------- Dex ---------------------------------------------------

    private List<Path> dexFiles = List.of();

    private void dex() {
        Path classesJar = workDir().resolve("classes.jar");
        writeClassesJar(project.compilation.layout.resolveClassDir(), classesJar);
        List<Path> jars = runtimeClasspath().stream()
                .filter(path -> path.getFileName().toString().endsWith(".jar"))
                .filter(Files::isRegularFile)
                .toList();
        dexFiles = settings.dexer().dex(classesJar, jars, DEBUG, workDir());
    }

    private static void writeClassesJar(Path classDir, Path target) {
        JkUtilsPath.createDirectories(target.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            if (Files.isDirectory(classDir)) {
                for (Path file : Zips.sortedFiles(classDir)) {
                    String name = Zips.relativePath(classDir, file);
                    if (name.endsWith(".class")) {
                        Zips.putFile(zip, name, file);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ----------------------------------- APK ---------------------------------------------------

    /**
     * Creates the signed APK from the linked resources, the compiled classes and the dependencies.
     */
    void createApk(Path target) {
        if (!Files.isRegularFile(linkedResources())) {
            throw new IllegalStateException("No linked resources found at " + linkedResources()
                    + ": compile the project first.");
        }
        Path fingerprintFile = workDir().resolve("apk-fingerprint.txt");
        String fingerprint = apkFingerprint(target);
        if (Files.isRegularFile(target) && fingerprint.equals(AndroidLibraryBuild.readQuietly(fingerprintFile))) {
            JkLog.info("APK is up to date: %s", target);
            return;
        }
        JkUtilsPath.deleteIfExists(fingerprintFile);
        task("dex", this::dex);
        Path unsigned = workDir().resolve("unsigned.apk");
        JkUtilsPath.createDirectories(target.getParent());
        task("package-apk", () -> {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(unsigned))) {
                Set<String> names = new HashSet<>();
                copyEntries(linkedResources(), zip, names, name -> name);
                for (int i = 0; i < dexFiles.size(); i++) {
                    putOnce(zip, names, dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
                }
                addNativeLibs(zip, names, "lib");
                addJavaResources(zip, names, "");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        task("sign-apk", () -> settings.signing().signApk(unsigned, target, settings.keystore(), settings.minSdk()));
        JkUtilsPath.deleteIfExists(unsigned);
        AndroidLibraryBuild.writeQuietly(fingerprintFile, fingerprint);
        JkLog.info("APK created at %s", target);
    }

    // Everything the APK is made of: the classes, the linked resources and the dependencies
    private String apkFingerprint(Path target) {
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(AndroidLibraryBuild.OUTPUT_FORMAT).append('\n');
        sb.append("target=").append(target.toAbsolutePath()).append('\n');
        sb.append("minSdk=").append(settings.minSdk()).append('\n');
        sb.append("keystore=").append(settings.keystore()).append('\n');
        sb.append("dexer=").append(settings.dexer().version()).append('\n');
        sb.append("classes=").append(checksum(project.compilation.layout.resolveClassDir())).append('\n');
        sb.append("resources=").append(fileStamp(linkedResources())).append('\n');
        runtimeClasspath().forEach(path -> sb.append("dep=").append(fileStamp(path)).append('\n'));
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
    private void addNativeLibs(ZipOutputStream zip, Set<String> names, String prefix) throws IOException {
        for (AarArchive aar : aars()) {
            Path jni = aar.getDir().resolve("jni");
            if (!Files.isDirectory(jni)) {
                continue;
            }
            for (Path file : Zips.sortedFiles(jni)) {
                putOnce(zip, names, prefix + "/" + Zips.relativePath(jni, file), Files.readAllBytes(file), false);
            }
        }
    }

    // Non-class files of the project and of the dependency jars, as Kotlin metadata or service files
    private void addJavaResources(ZipOutputStream zip, Set<String> names, String prefix) throws IOException {
        Path classDir = project.compilation.layout.resolveClassDir();
        if (Files.isDirectory(classDir)) {
            for (Path file : Zips.sortedFiles(classDir)) {
                String name = Zips.relativePath(classDir, file);
                if (isJavaResource(name)) {
                    putOnce(zip, names, prefix + name, Files.readAllBytes(file), true);
                }
            }
        }
        for (Path jar : runtimeClasspath()) {
            if (!jar.getFileName().toString().endsWith(".jar") || !Files.isRegularFile(jar)) {
                continue;
            }
            try (ZipFile zipFile = new ZipFile(jar.toFile())) {
                List<? extends ZipEntry> entries = zipFile.stream()
                        .filter(entry -> !entry.isDirectory() && isJavaResource(entry.getName()))
                        .sorted(Comparator.comparing(ZipEntry::getName))
                        .toList();
                for (ZipEntry entry : entries) {
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        putOnce(zip, names, prefix + entry.getName(), in.readAllBytes(), true);
                    }
                }
            }
        }
    }

    // Excludes the files that the Android Gradle plugin excludes by default
    static boolean isJavaResource(String name) {
        if (name.endsWith(".class") || name.endsWith("/") || name.endsWith(".kotlin_metadata")) {
            return false;
        }
        String fileName = name.substring(name.lastIndexOf('/') + 1);
        if (fileName.startsWith(".") || fileName.startsWith("_") || fileName.endsWith("~")) {
            return false;
        }
        String upper = name.toUpperCase(Locale.ROOT);
        if (Set.of("LICENSE", "LICENSE.TXT", "NOTICE", "NOTICE.TXT").contains(upper)) {
            return false;
        }
        if (upper.startsWith("META-INF/")) {
            String inMetaInf = upper.substring("META-INF/".length());
            if (inMetaInf.equals("MANIFEST.MF") || inMetaInf.startsWith("LICENSE") || inMetaInf.startsWith("NOTICE")
                    || inMetaInf.startsWith("MAVEN/")
                    || inMetaInf.startsWith("VERSIONS/") || inMetaInf.startsWith("PROGUARD/")
                    || inMetaInf.startsWith("COM.ANDROID.TOOLS/")) {
                return false;
            }
            if (!inMetaInf.contains("/") && (inMetaInf.endsWith(".SF") || inMetaInf.endsWith(".RSA")
                    || inMetaInf.endsWith(".DSA") || inMetaInf.endsWith(".EC"))) {
                return false;
            }
        }
        return true;
    }

    private static void putOnce(ZipOutputStream zip, Set<String> names, String name, byte[] bytes,
                                boolean compressed) throws IOException {
        if (!names.add(name)) {
            JkLog.verbose("Duplicate entry %s ignored: the first one is kept.", name);
            return;
        }
        Zips.putBytes(zip, name, bytes, compressed);
    }

    // Copies the entries of a zip produced by aapt2, keeping the uncompressed ones (as resources.arsc) uncompressed
    private static void copyEntries(Path source, ZipOutputStream zip, Set<String> names,
                                    java.util.function.UnaryOperator<String> renamer) throws IOException {
        try (ZipFile zipFile = new ZipFile(source.toFile())) {
            List<? extends ZipEntry> entries = zipFile.stream().filter(entry -> !entry.isDirectory()).toList();
            for (ZipEntry entry : entries) {
                String name = renamer.apply(entry.getName());
                if (name == null) {
                    continue;
                }
                try (InputStream in = zipFile.getInputStream(entry)) {
                    putOnce(zip, names, name, in.readAllBytes(), entry.getMethod() != ZipEntry.STORED);
                }
            }
        }
    }

    private static void task(String name, Runnable runnable) {
        JkLog.startTask(name);
        try {
            runnable.run();
        } finally {
            JkLog.endTask();
        }
    }

    // ----------------------------------- Bundle ------------------------------------------------

    /**
     * Creates the signed Android App Bundle (AAB). The project must be compiled.
     */
    void createBundle(Path target) {
        if (!Files.isRegularFile(stableIds())) {
            throw new IllegalStateException("No linked resources found in " + workDir()
                    + ": compile the project first.");
        }
        Aapt2 aapt2 = settings.aapt2();
        List<AarArchive> aars = aars();
        Path protoResources = workDir().resolve("resources-proto.ap_");
        List<String> args = linkArgs(aapt2, aars, settings.androidJar());
        args.addAll(List.of("--proto-format", "--stable-ids", stableIds().toString(),
                "-o", protoResources.toString()));
        aapt2.link(args);
        dex();

        Path module = workDir().resolve("base.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(module))) {
            Set<String> names = new HashSet<>();
            copyEntries(protoResources, zip, names, AndroidAppBuild::bundleEntryName);
            for (int i = 0; i < dexFiles.size(); i++) {
                putOnce(zip, names, "dex/" + dexName(i), Files.readAllBytes(dexFiles.get(i)), true);
            }
            addNativeLibs(zip, names, "lib");
            addJavaResources(zip, names, "root/");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JkUtilsPath.createDirectories(target.getParent());
        JkUtilsPath.deleteIfExists(target);
        settings.tools().runJava(Tools.BUNDLETOOL + ":" + settings.bundletoolVersion(),
                "com.android.tools.build.bundletool.BundleToolMain",
                List.of("build-bundle", "--modules=" + module, "--output=" + target));
        Signing.signBundle(target, settings.keystore());
        JkUtilsPath.deleteIfExists(module);
        JkLog.info("Bundle created at %s", target);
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

        int versionCode();

        String versionName();

        String manifestMergerVersion();

        String bundletoolVersion();

        Tools tools();

        Dexer dexer();

        Signing signing();

        Path keystore();
    }

}
