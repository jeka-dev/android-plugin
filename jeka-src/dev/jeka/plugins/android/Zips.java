package dev.jeka.plugins.android;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes reproducible zip files: entries have a fixed time and are added in a stable order.
 */
final class Zips {

    // Fixed time, so that the same inputs give the same archive
    static final long ENTRY_TIME = 315532800000L + 2000L;  // 1980-01-01T00:00:02Z

    private Zips() {
    }

    /**
     * Opens a zip file for writing. A fast one is compressed with the fastest level: for the archives read only by
     * the build, and for the outputs of debug builds. The others keep the default level.
     */
    static ZipOutputStream open(Path file, boolean fast) throws IOException {
        return open(Files.newOutputStream(file), fast);
    }

    static ZipOutputStream open(OutputStream out, boolean fast) {
        ZipOutputStream zip = new ZipOutputStream(out);
        if (fast) {
            zip.setLevel(Deflater.BEST_SPEED);
        }
        return zip;
    }

    static void putFile(ZipOutputStream zip, String name, Path file) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(ENTRY_TIME);
        zip.putNextEntry(entry);
        try (OutputStream out = new NonClosingOutputStream(zip)) {
            Files.copy(file, out);
        }
        zip.closeEntry();
    }

    static void putBytes(ZipOutputStream zip, String name, byte[] bytes, boolean compressed) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(ENTRY_TIME);
        if (!compressed) {
            CRC32 crc = new CRC32();
            crc.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCompressedSize(bytes.length);
            entry.setCrc(crc.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    /**
     * Adds the files of the specified directory, with their path relative to it, prefixed by
     * <code>entryPrefix</code> (no prefix if empty).
     */
    static void putDir(ZipOutputStream zip, String entryPrefix, Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        String prefix = entryPrefix.isEmpty() ? "" : entryPrefix + "/";
        for (Path file : sortedFiles(dir)) {
            putFile(zip, prefix + relativePath(dir, file), file);
        }
    }

    static List<Path> sortedFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> relativePath(dir, path)))
                    .toList();
        }
    }

    static String relativePath(Path dir, Path file) {
        return dir.relativize(file).toString().replace('\\', '/');
    }

    private static final class NonClosingOutputStream extends FilterOutputStream {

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

}
