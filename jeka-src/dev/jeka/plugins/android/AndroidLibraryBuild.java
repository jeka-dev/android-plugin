package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.project.JkProject;
import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The steps of an Android library build, around the Java compilation of the project: resource processing and
 * <code>R</code> class generation before, AAR packaging after.
 */
final class AndroidLibraryBuild {

    static final String R_SOURCES_DIR_NAME = "android-r";

    private static final String AAR_METADATA = """
            aarFormatVersion=1.0
            aarMetadataVersion=1.0
            minCompileSdk=1
            minCompileSdkExtension=0
            minAndroidGradlePluginVersion=1.0.0
            """;

    // Fixed time, so that the same inputs give the same AAR
    private static final long ZIP_ENTRY_TIME = 315532800000L + 2000L;  // 1980-01-01T00:00:02Z

    private final JkProject project;

    private final AndroidSettings settings;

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

    Path consumerRules() {
        return project.getBaseDir().resolve("consumer-rules.pro");
    }

    Path workDir() {
        return project.getOutputDir().resolve("android");
    }

    Path processedManifest() {
        return workDir().resolve("AndroidManifest.xml");
    }

    Path rTxt() {
        return workDir().resolve("R.txt");
    }

    Path aarPath() {
        return project.artifactLocator.getArtifactPath("", "aar");
    }

    private Path rSourceDir() {
        return project.compilation.layout.resolveGeneratedSourceDir().resolve(R_SOURCES_DIR_NAME);
    }

    // ----------------------------------- R generation ------------------------------------------

    /**
     * Processes the manifest and resources, and generates the <code>R</code> classes of the library and of its
     * AAR dependencies. Skipped when the inputs are unchanged.
     */
    void generateRClasses(Path generatedSourceDir) {
        List<AarArchive> aars = AarDependencies.aarsOf(project.compilation.resolveDependenciesAsFiles());
        Path androidJar = settings.androidJar();
        Path fingerprintFile = workDir().resolve("resources-fingerprint.txt");
        String fingerprint = resourcesFingerprint(aars, androidJar);
        if (fingerprint.equals(readQuietly(fingerprintFile)) && Files.isRegularFile(rTxt())
                && Files.isDirectory(generatedSourceDir)) {
            JkLog.info("Android resources are up to date.");
            return;
        }
        JkUtilsPath.deleteIfExists(fingerprintFile);
        JkPathTree.of(generatedSourceDir).createIfNotExist().deleteContent();
        JkUtilsPath.createDirectories(workDir());

        AndroidManifests.processLibraryManifest(sourceManifest(), settings.namespace(), settings.minSdk(),
                processedManifest());

        Aapt2 aapt2 = settings.aapt2();
        Path compiledRes = workDir().resolve("compiled-res.zip");
        JkUtilsPath.deleteIfExists(compiledRes);
        boolean hasRes = hasFiles(resDir());
        if (hasRes) {
            aapt2.compileDir(resDir(), compiledRes);
        }

        // Symbols of the library only: references to other libraries are not checked by --merge-only
        List<String> linkArgs = new ArrayList<>(List.of("--static-lib", "--merge-only",
                "-I", androidJar.toString(),
                "--manifest", processedManifest().toString(),
                "--auto-add-overlay", "--non-final-ids",
                "--java", generatedSourceDir.toString(),
                "--output-text-symbols", rTxt().toString(),
                "-o", workDir().resolve("resources.ap_").toString()));
        if (hasRes) {
            linkArgs.addAll(List.of("-R", compiledRes.toString()));
        }
        aapt2.link(linkArgs);

        // Checks that the references to resources of the dependencies resolve
        if (hasRes) {
            verifyResources(aapt2, androidJar, aars, compiledRes);
        }

        // R classes of the AAR dependencies, to compile against
        Map<String, RClassWriter> writers = new LinkedHashMap<>();
        for (AarArchive aar : aars) {
            String packageName = aar.packageName();
            if (packageName == null || packageName.equals(settings.namespace()) || !Files.isRegularFile(aar.rTxt())) {
                continue;
            }
            writers.computeIfAbsent(packageName, k -> new RClassWriter()).addSymbols(aar.rTxt());
        }
        writers.forEach((packageName, writer) -> writer.write(generatedSourceDir, packageName));
        JkLog.info("R classes generated for %s and %s AAR dependencies.", settings.namespace(), writers.size());
        writeQuietly(fingerprintFile, fingerprint);
    }

    private void verifyResources(Aapt2 aapt2, Path androidJar, List<AarArchive> aars, Path compiledRes) {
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
        args.addAll(List.of("-R", compiledRes.toString()));
        aapt2.link(args);
        JkUtilsPath.deleteIfExists(workDir().resolve("resources-verify.ap_"));
    }

    private String resourcesFingerprint(List<AarArchive> aars, Path androidJar) {
        StringBuilder sb = new StringBuilder();
        sb.append("namespace=").append(settings.namespace()).append('\n');
        sb.append("minSdk=").append(settings.minSdk()).append('\n');
        sb.append("android.jar=").append(androidJar).append('\n');
        sb.append("aapt2=").append(settings.aapt2().getVersion()).append('\n');
        sb.append("manifest=").append(Files.isRegularFile(sourceManifest())
                ? readQuietly(sourceManifest()) : "none").append('\n');
        sb.append("res=").append(hasFiles(resDir()) ? JkPathTree.of(resDir()).checksum("SHA-256") : "none").append('\n');
        aars.forEach(aar -> sb.append("aar=").append(aar.getDir().getFileName()).append('\n'));
        return sha256(sb.toString());
    }

    // ----------------------------------- AAR packaging -----------------------------------------

    /**
     * Creates the AAR from the compiled classes, the resources, the processed manifest and the symbols.
     */
    void createAar(Path target) {
        Path classDir = project.compilation.layout.resolveClassDir();
        Set<String> rPackagePaths = rPackagePaths();
        JkUtilsPath.createDirectories(target.getParent());
        Path classesJar = workDir().resolve("classes.jar");
        writeClassesJar(classDir, rPackagePaths, classesJar);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            putFile(zip, "AndroidManifest.xml", processedManifest());
            putFile(zip, "classes.jar", classesJar);
            putFile(zip, "R.txt", rTxt());
            putBytes(zip, "META-INF/com/android/build/gradle/aar-metadata.properties",
                    AAR_METADATA.getBytes(StandardCharsets.UTF_8));
            putDir(zip, "res", resDir());
            putDir(zip, "assets", assetsDir());
            if (Files.isRegularFile(consumerRules())) {
                putFile(zip, "proguard.txt", consumerRules());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JkLog.info("AAR created at %s", target);
    }

    // The R classes are generated again by the consumers of the library: they must not be in the AAR
    private Set<String> rPackagePaths() {
        Path rSourceDir = rSourceDir();
        if (!Files.isDirectory(rSourceDir)) {
            return Set.of(settings.namespace().replace('.', '/'));
        }
        try (Stream<Path> files = Files.walk(rSourceDir)) {
            Set<String> result = files.filter(path -> path.getFileName().toString().equals("R.java"))
                    .map(path -> rSourceDir.relativize(path.getParent()).toString().replace('\\', '/'))
                    .collect(Collectors.toCollection(TreeSet::new));
            result.add(settings.namespace().replace('.', '/'));
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static boolean isRClass(String relativePath, Set<String> rPackagePaths) {
        int slash = relativePath.lastIndexOf('/');
        String packagePath = slash < 0 ? "" : relativePath.substring(0, slash);
        String fileName = relativePath.substring(slash + 1);
        return rPackagePaths.contains(packagePath) && (fileName.equals("R.class") || fileName.startsWith("R$"));
    }

    private static void writeClassesJar(Path classDir, Set<String> rPackagePaths, Path target) {
        JkUtilsPath.createDirectories(target.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            if (Files.isDirectory(classDir)) {
                for (Path file : sortedFiles(classDir)) {
                    String relativePath = classDir.relativize(file).toString().replace('\\', '/');
                    if (!isRClass(relativePath, rPackagePaths)) {
                        putFile(zip, relativePath, file);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void putDir(ZipOutputStream zip, String entryPrefix, Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        for (Path file : sortedFiles(dir)) {
            putFile(zip, entryPrefix + "/" + dir.relativize(file).toString().replace('\\', '/'), file);
        }
    }

    private static List<Path> sortedFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> dir.relativize(path).toString().replace('\\', '/')))
                    .toList();
        }
    }

    private static void putFile(ZipOutputStream zip, String name, Path file) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(ZIP_ENTRY_TIME);
        zip.putNextEntry(entry);
        try (OutputStream out = new NonClosingOutputStream(zip)) {
            Files.copy(file, out);
        }
        zip.closeEntry();
    }

    private static void putBytes(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(ZIP_ENTRY_TIME);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    // ----------------------------------- Utils -------------------------------------------------

    private static boolean hasFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            return files.anyMatch(Files::isRegularFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String readQuietly(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeQuietly(Path file, String content) {
        try {
            Files.writeString(file, content);
        } catch (IOException e) {
            JkLog.verbose("Cannot write %s: %s", file, e.getMessage());
        }
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class NonClosingOutputStream extends java.io.FilterOutputStream {

        NonClosingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }

    /**
     * Settings of the build, read lazily from the KBean.
     */
    interface AndroidSettings {

        String namespace();

        int minSdk();

        Path androidJar();

        Aapt2 aapt2();
    }

}
