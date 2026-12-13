package dev.jeka.plugins.android;

import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Caches the class files of the R classes of the AAR dependencies, in <i>~/.jeka/cache/android/r-classes</i>: each
 * library of a build compiles against the R classes of its dependencies, the same ones for many modules.
 * <p>
 * An entry is keyed by the package and by the folders of the extracted AARs holding the symbols. These folders are
 * named after the checksum of their AAR (see {@link AarArchive}), and their <i>R.txt</i> is never modified: same
 * folders, same R classes.
 */
final class RClassCache {

    // Changed when RClassBytecode generates different class files from the same symbols
    static final String FORMAT = "1";

    private RClassCache() {
    }

    static Path cacheDir() {
        return AarArchive.cacheDir().resolveSibling("r-classes");
    }

    /**
     * Returns the class files of the R class of the specified package, declaring the symbols of the specified files,
     * keyed by their path. Read from the cache when the symbol files are those of extracted AARs.
     */
    static Map<String, byte[]> classFiles(String packageName, List<Path> rTxts) {
        String key = key(packageName, rTxts);
        if (key == null) {
            return generate(packageName, rTxts);
        }
        return readOrGenerate(key, packageName, rTxts);
    }

    // Null when a symbol file is not in an extracted AAR, whose folder tells its content
    static String key(String packageName, List<Path> rTxts) {
        Path aarCacheDir = AarArchive.cacheDir().toAbsolutePath().normalize();
        StringBuilder sb = new StringBuilder("format=").append(FORMAT).append('\n')
                .append("package=").append(packageName).append('\n');
        for (Path rTxt : rTxts) {
            Path dir = rTxt.toAbsolutePath().normalize().getParent();
            if (dir == null || !aarCacheDir.equals(dir.getParent())) {
                return null;
            }
            sb.append(dir.getFileName()).append('\n');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, byte[]> generate(String packageName, List<Path> rTxts) {
        RClassWriter writer = new RClassWriter();
        rTxts.forEach(writer::addSymbols);
        return writer.classFiles(packageName);
    }

    private static Map<String, byte[]> readOrGenerate(String key, String packageName, List<Path> rTxts) {
        Path file = cacheDir().resolve(key + ".jar");
        if (Files.isRegularFile(file)) {
            try {
                return read(file);
            } catch (IOException e) {
                // Damaged: generated again
            }
        }
        Map<String, byte[]> result = generate(packageName, rTxts);
        write(file, result);
        return result;
    }

    private static Map<String, byte[]> read(Path file) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                result.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
            }
        }
        return result;
    }

    // Through a temporary file, moved atomically: other builds may read or write the same entry at the same time
    private static void write(Path file, Map<String, byte[]> classFiles) {
        try {
            JkUtilsPath.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "r-classes-", ".tmp");
            try (ZipOutputStream zip = Zips.open(temp, true)) {
                for (Map.Entry<String, byte[]> entry : classFiles.entrySet()) {
                    Zips.putBytes(zip, entry.getKey(), entry.getValue(), false);
                }
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                JkUtilsPath.deleteQuietly(temp, false);
                if (!Files.isRegularFile(file)) {
                    throw e;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write the R classes cache file " + file, e);
        }
    }

}
