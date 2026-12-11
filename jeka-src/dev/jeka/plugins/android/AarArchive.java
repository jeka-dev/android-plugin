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
