package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;

import java.io.Closeable;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes an APK or a bundle module: reproducible entries, each name once, and uncompressed entries aligned as
 * zipalign does (4 bytes, 16 KB pages for native libraries), so that an unsigned APK is aligned too.
 */
final class ApkZipWriter implements Closeable {

    static final int ALIGNMENT = 4;

    static final int NATIVE_LIB_ALIGNMENT = 16384;

    // Extra field of zipalign, holding the alignment, followed by the padding
    private static final int ALIGNMENT_EXTRA_ID = 0xD935;

    private static final int LOCAL_HEADER_SIZE = 30;

    private final CountingOutputStream counter;

    private final ZipOutputStream zip;

    private final Set<String> names = new HashSet<>();

    /**
     * @param fast whether the entries are compressed with the fastest level, for debug builds
     */
    ApkZipWriter(Path file, boolean fast) throws IOException {
        this.counter = new CountingOutputStream(Files.newOutputStream(file));
        this.zip = Zips.open(counter, fast);
    }

    /**
     * Adds an entry, unless one of this name was added before: the first one is kept.
     */
    void put(String name, byte[] bytes, boolean compressed) throws IOException {
        if (!names.add(name)) {
            JkLog.verbose("Duplicate entry %s ignored: the first one is kept.", name);
            return;
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(Zips.ENTRY_TIME);
        if (!compressed) {
            CRC32 crc = new CRC32();
            crc.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCompressedSize(bytes.length);
            entry.setCrc(crc.getValue());
            entry.setExtra(alignmentExtra(name));
        }
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    boolean contains(String name) {
        return names.contains(name);
    }

    // The previous entry is complete when a new one starts: the counter is the offset of its local header
    private byte[] alignmentExtra(String name) {
        int alignment = name.endsWith(".so") ? NATIVE_LIB_ALIGNMENT : ALIGNMENT;
        long dataOffsetWithoutPadding = counter.count + LOCAL_HEADER_SIZE
                + name.getBytes(StandardCharsets.UTF_8).length + 6;
        int padding = (int) ((alignment - dataOffsetWithoutPadding % alignment) % alignment);
        byte[] extra = new byte[6 + padding];
        extra[0] = (byte) (ALIGNMENT_EXTRA_ID & 0xFF);
        extra[1] = (byte) (ALIGNMENT_EXTRA_ID >> 8);
        int dataSize = 2 + padding;
        extra[2] = (byte) (dataSize & 0xFF);
        extra[3] = (byte) (dataSize >> 8);
        extra[4] = (byte) (alignment & 0xFF);
        extra[5] = (byte) (alignment >> 8);
        return extra;
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    private static final class CountingOutputStream extends FilterOutputStream {

        private long count;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }

}
