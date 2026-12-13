package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.system.JkLocator;
import dev.jeka.core.api.utils.JkUtilsPath;
import dev.jeka.core.api.utils.JkUtilsZip;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * An AAR dependency, extracted in the JeKa cache so that its jars, resources and symbols can be used by a build.
 */
final class AarArchive {

    private static final String MARKER = ".jeka-aar";

    private static final Map<String, AarArchive> EXTRACTED = new ConcurrentHashMap<>();

    private final Path dir;

    private AarArchive(Path dir) {
        this.dir = dir;
    }

    static Path cacheDir() {
        return JkLocator.getCacheDir().resolve("android").resolve("aars");
    }

    static boolean isAar(Path file) {
        return file.getFileName().toString().endsWith(".aar");
    }

    /**
     * Extracts the specified AAR, unless already extracted, and returns it.
     */
    static AarArchive extract(Path aarFile) {
        String key;
        try {
            key = aarFile.toAbsolutePath().normalize() + "|" + Files.size(aarFile) + "|"
                    + Files.getLastModifiedTime(aarFile).toMillis();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return EXTRACTED.computeIfAbsent(key, k -> doExtract(aarFile));
    }

    private static AarArchive doExtract(Path aarFile) {
        String name = aarFile.getFileName().toString();
        String baseName = name.substring(0, name.length() - ".aar".length());
        String sha1 = JkPathFile.of(aarFile).getChecksum("SHA-1").substring(0, 12);
        Path dir = cacheDir().resolve(baseName + "-" + sha1);
        if (!Files.exists(dir.resolve(MARKER))) {
            JkUtilsPath.createDirectories(cacheDir());
            try {
                Path temp = Files.createTempDirectory(cacheDir(), baseName + "-");
                JkUtilsZip.unzip(aarFile, temp);
                Files.writeString(temp.resolve(MARKER), aarFile.toString());
                try {
                    Files.move(temp, dir, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    // Extracted concurrently by another process
                    JkUtilsPath.deleteQuietly(temp, false);
                    if (!Files.exists(dir.resolve(MARKER))) {
                        throw e;
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot extract " + aarFile, e);
            }
        }
        return new AarArchive(dir);
    }

    /**
     * Deletes the extractions of former contents of the specified AAR, as the AAR of a module of the build, just
     * created: classpaths read from the resolution cache can't point to their outdated classes, as the cache
     * resolves again when a file is missing.
     */
    static void deleteOutdatedExtractions(Path aarFile) {
        Path cacheDir = cacheDir();
        if (!Files.isDirectory(cacheDir)) {
            return;
        }
        String name = aarFile.getFileName().toString();
        String baseName = name.substring(0, name.length() - ".aar".length());
        String current = baseName + "-" + JkPathFile.of(aarFile).getChecksum("SHA-1").substring(0, 12);
        java.util.regex.Pattern extraction = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(baseName) + "-[0-9a-f]{12}");
        try (Stream<Path> dirs = Files.list(cacheDir)) {
            dirs.filter(dir -> extraction.matcher(dir.getFileName().toString()).matches())
                    .filter(dir -> !dir.getFileName().toString().equals(current))
                    .forEach(dir -> JkUtilsPath.deleteQuietly(dir, false));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the extracted AAR containing the specified file, if it is a jar of an extracted AAR.
     */
    static Optional<AarArchive> ofExtractedFile(Path file) {
        Path absolute = file.toAbsolutePath().normalize();
        Path cacheDir = cacheDir().toAbsolutePath().normalize();
        if (!absolute.startsWith(cacheDir) || absolute.getNameCount() <= cacheDir.getNameCount()) {
            return Optional.empty();
        }
        Path dir = cacheDir.resolve(absolute.getName(cacheDir.getNameCount()));
        return Files.exists(dir.resolve(MARKER)) ? Optional.of(new AarArchive(dir)) : Optional.empty();
    }

    Path getDir() {
        return dir;
    }

    /**
     * Returns the jars of this AAR, to put in the classpath: <i>classes.jar</i>, then the <i>libs/*.jar</i>.
     */
    List<Path> jars() {
        List<Path> result = new ArrayList<>();
        Path classesJar = dir.resolve("classes.jar");
        if (Files.isRegularFile(classesJar)) {
            result.add(classesJar);
        }
        Path libs = dir.resolve("libs");
        if (Files.isDirectory(libs)) {
            try (Stream<Path> files = Files.list(libs)) {
                files.filter(path -> path.toString().endsWith(".jar")).sorted().forEach(result::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return result;
    }

    Path resDir() {
        return dir.resolve("res");
    }

    boolean hasResources() {
        Path res = resDir();
        if (!Files.isDirectory(res)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(res)) {
            return files.anyMatch(Files::isRegularFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the minimum compile SDK declared by this AAR in its metadata, 0 if none.
     */
    int minCompileSdk() {
        Path metadata = dir.resolve("META-INF/com/android/build/gradle/aar-metadata.properties");
        if (!Files.isRegularFile(metadata)) {
            return 0;
        }
        java.util.Properties properties = new java.util.Properties();
        try (java.io.Reader reader = Files.newBufferedReader(metadata)) {
            properties.load(reader);
        } catch (IOException e) {
            return 0;
        }
        try {
            return Integer.parseInt(properties.getProperty("minCompileSdk", "0").trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Returns the name of the AAR file, without extension, as <i>appcompat-1.7.0</i>.
     */
    String displayName() {
        String name = dir.getFileName().toString();
        int dash = name.lastIndexOf('-');
        return dash < 0 ? name : name.substring(0, dash);
    }

    /**
     * Fails if some of the AARs need a compile SDK greater than the one used, as the Android Gradle plugin does.
     */
    static void checkCompileSdk(List<AarArchive> aars, String compileSdk) {
        int used = compileSdkLevel(compileSdk);
        if (used <= 0) {
            return;
        }
        List<String> problems = new ArrayList<>();
        int needed = 0;
        for (AarArchive aar : aars) {
            int min = aar.minCompileSdk();
            if (min > used) {
                problems.add(aar.displayName() + " needs compileSdk " + min);
                needed = Math.max(needed, min);
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Dependencies need a greater compileSdk than " + compileSdk + ":\n  "
                    + String.join("\n  ", problems) + "\nSet '@android.compileSdk=" + needed
                    + "', or use older versions of these dependencies.");
        }
    }

    static int compileSdkLevel(String compileSdk) {
        String major = compileSdk.trim().replaceFirst("^android-", "").split("[.-]")[0];
        try {
            return Integer.parseInt(major);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    Path rTxt() {
        return dir.resolve("R.txt");
    }

    /**
     * Returns the package of this AAR, read from its manifest, or <code>null</code> if it has none.
     */
    String packageName() {
        return AndroidManifests.packageOf(dir.resolve("AndroidManifest.xml"));
    }

    /**
     * Returns the resources of this AAR compiled by aapt2, compiling them on first call.
     */
    Path compiledResources(Aapt2 aapt2) {
        Path target = dir.resolve("compiled-res-" + aapt2.getVersion() + ".zip");
        if (!Files.isRegularFile(target)) {
            try {
                Path temp = Files.createTempFile(dir, "compiled-res-", ".zip");
                Files.delete(temp);
                aapt2.compileDir(resDir(), temp);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return target;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AarArchive other && other.dir.equals(dir);
    }

    @Override
    public int hashCode() {
        return dir.hashCode();
    }

    @Override
    public String toString() {
        return dir.getFileName().toString();
    }

}
