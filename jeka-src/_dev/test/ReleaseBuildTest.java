package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseBuildTest {

    @TempDir
    Path tempDir;

    @Test
    void parseFields_readsTypeNameAndValue_laterEntriesWin() throws Exception {
        List<?> fields = (List<?>) Internals.invokeStatic("BuildConfigs", "parseFields",
                (Object) new String[] {"String API_URL=\"https://a.com/x;y\"; int RETRIES=3",
                        "int RETRIES=5; boolean FLAG = true", null});
        assertEquals(3, fields.size());
        assertEquals("String", Internals.invoke(fields.get(0), "type"));
        assertEquals("API_URL", Internals.invoke(fields.get(0), "name"));
        assertEquals("\"https://a.com/x;y\"", Internals.invoke(fields.get(0), "value"));
        assertEquals("5", Internals.invoke(fields.get(1), "value"));
        assertEquals("FLAG", Internals.invoke(fields.get(2), "name"));
        for (String invalid : List.of("API_URL=\"x\"", "String 1X=\"x\"", "int X=", "int X")) {
            Exception e = assertThrows(IllegalArgumentException.class, () -> Internals.invokeStatic("BuildConfigs",
                    "parseFields", (Object) new String[] {invalid}));
            assertTrue(e.getMessage().contains("Invalid BuildConfig field"), e.getMessage());
        }
    }

    @Test
    void resValues_areWrittenEscaped_andTheFileRemovedWhenNone() throws Exception {
        List<?> values = (List<?>) Internals.invokeStatic("BuildConfigs", "parseResValues",
                (Object) new String[] {"string label=Tom's <app> & co; bool enabled=true"});
        Path resDir = tempDir.resolve("res");
        Internals.invokeStatic("BuildConfigs", "writeResValues", resDir, values);
        String xml = Files.readString(resDir.resolve("values/generated.xml"));
        assertTrue(xml.contains("<string name=\"label\">Tom\\'s &lt;app&gt; &amp; co</string>"), xml);
        assertTrue(xml.contains("<bool name=\"enabled\">true</bool>"), xml);

        Internals.invokeStatic("BuildConfigs", "writeResValues", resDir, List.of());
        assertFalse(Files.exists(resDir.resolve("values/generated.xml")));
        assertThrows(IllegalArgumentException.class, () -> Internals.invokeStatic("BuildConfigs", "parseResValues",
                (Object) new String[] {"drawable icon=x"}));
    }

    @Test
    void writeBuildConfig_writesTheFields_andKeepsAnUnchangedFile() throws Exception {
        List<?> fields = (List<?>) Internals.invokeStatic("BuildConfigs", "parseFields",
                (Object) new String[] {"boolean DEBUG=false; String NAME=\"x\""});
        Internals.invokeStatic("BuildConfigs", "writeBuildConfig", tempDir, "com.example", fields);
        Path file = tempDir.resolve("com/example/BuildConfig.java");
        String source = Files.readString(file);
        assertTrue(source.contains("package com.example;"), source);
        assertTrue(source.contains("public static final boolean DEBUG = false;"), source);
        assertTrue(source.contains("public static final String NAME = \"x\";"), source);

        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1000));
        Internals.invokeStatic("BuildConfigs", "writeBuildConfig", tempDir, "com.example", fields);
        assertEquals(1000, Files.getLastModifiedTime(file).toMillis());
    }

    @Test
    void apkZipWriter_alignsUncompressedEntries() throws Exception {
        Path apk = tempDir.resolve("test.apk");
        Class<?> writerClass = Class.forName(Internals.PACKAGE + "ApkZipWriter");
        var constructor = writerClass.getDeclaredConstructor(Path.class, boolean.class);
        constructor.setAccessible(true);
        Object writer = constructor.newInstance(apk, false);
        Internals.invoke(writer, "put", "AndroidManifest.xml", bytes("manifest", 37), true);
        Internals.invoke(writer, "put", "resources.arsc", bytes("arsc", 101), false);
        Internals.invoke(writer, "put", "lib/arm64-v8a/libx.so", bytes("so", 999), false);
        Internals.invoke(writer, "put", "a.txt", bytes("t", 3), false);
        Internals.invoke(writer, "put", "a.txt", bytes("ignored", 3), false);
        ((AutoCloseable) writer).close();

        try (ZipFile zip = new ZipFile(apk.toFile())) {
            assertEquals(4, zip.size());
            assertEquals(ZipEntry.STORED, zip.getEntry("resources.arsc").getMethod());
            assertArrayEquals(bytes("t", 3), zip.getInputStream(zip.getEntry("a.txt")).readAllBytes());
        }
        assertEquals(0, dataOffset(apk, "resources.arsc") % 4);
        assertEquals(0, dataOffset(apk, "a.txt") % 4);
        assertEquals(0, dataOffset(apk, "lib/arm64-v8a/libx.so") % 16384);
    }

    @Test
    void apkZipWriter_compressesFastOnlyWhenAsked() throws Exception {
        byte[] content = text(200_000);
        Path release = writeApk("release.apk", false, content);
        Path debug = writeApk("debug.apk", true, content);

        // Release: the default level, as before the fast compression of debug builds
        Path expected = tempDir.resolve("expected.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(expected))) {
            ZipEntry entry = new ZipEntry("classes.dex");
            entry.setTime(315532802000L);
            zip.putNextEntry(entry);
            zip.write(content);
            zip.closeEntry();
        }
        assertArrayEquals(Files.readAllBytes(expected), Files.readAllBytes(release));

        // Debug: the fastest level, same content
        assertNotEquals(Files.size(release), Files.size(debug));
        try (ZipFile zip = new ZipFile(debug.toFile())) {
            assertArrayEquals(content, zip.getInputStream(zip.getEntry("classes.dex")).readAllBytes());
        }
    }

    private Path writeApk(String name, boolean fast, byte[] content) throws Exception {
        Path apk = tempDir.resolve(name);
        Class<?> writerClass = Class.forName(Internals.PACKAGE + "ApkZipWriter");
        var constructor = writerClass.getDeclaredConstructor(Path.class, boolean.class);
        constructor.setAccessible(true);
        Object writer = constructor.newInstance(apk, fast);
        Internals.invoke(writer, "put", "classes.dex", content, true);
        ((AutoCloseable) writer).close();
        return apk;
    }

    // Text with repetitions at various distances, which the compression levels compress differently
    private static byte[] text(int size) {
        java.util.Random random = new java.util.Random(42);
        String[] words = {"android", "resource", "layout", "string", "drawable", "jeka", "build", "value", "id", "R"};
        StringBuilder sb = new StringBuilder();
        while (sb.length() < size) {
            sb.append(words[random.nextInt(words.length)]).append(random.nextInt(1000)).append(' ');
        }
        return sb.substring(0, size).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void extractFromJars_prefersTheR8Rules() throws Exception {
        Path both = jar("both.jar", "META-INF/proguard/p.pro", "-keep class P",
                "META-INF/com.android.tools/r8/r.pro", "-keep class R", "META-INF/com.android.tools/r8/sub/x.pro", "x");
        Path proguardOnly = jar("proguard.jar", "META-INF/proguard/p.pro", "-keep class Q");
        Path none = jar("none.jar", "a/B.txt", "b");
        Path rulesDir = Files.createDirectories(tempDir.resolve("rules"));
        List<?> rules = (List<?>) Internals.invokeStatic("ProguardRules", "extractFromJars",
                List.of(both, proguardOnly, none), rulesDir);
        assertEquals(2, rules.size());
        assertEquals("-keep class R", Files.readString((Path) rules.get(0)));
        assertEquals("-keep class Q", Files.readString((Path) rules.get(1)));
    }

    private Path jar(String name, String... entriesAndContents) throws IOException {
        Path jar = tempDir.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < entriesAndContents.length; i += 2) {
                zip.putNextEntry(new ZipEntry(entriesAndContents[i]));
                zip.write(entriesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return jar;
    }

    private static byte[] bytes(String seed, int size) {
        byte[] result = new byte[size];
        byte[] seedBytes = seed.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < size; i++) {
            result[i] = seedBytes[i % seedBytes.length];
        }
        return result;
    }

    // Offset of the data of an entry: its local header offset, read in the central directory, plus the header
    private static long dataOffset(Path zipFile, String name) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(zipFile.toFile(), "r")) {
            long length = file.length();
            long eocd = length - 22;
            while (eocd >= 0) {
                file.seek(eocd);
                if (Integer.reverseBytes(file.readInt()) == 0x06054b50) {
                    break;
                }
                eocd--;
            }
            file.seek(eocd + 16);
            long centralDirectory = Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));
            long pos = centralDirectory;
            while (true) {
                file.seek(pos);
                if (Integer.reverseBytes(file.readInt()) != 0x02014b50) {
                    throw new IllegalStateException(name + " not found");
                }
                file.seek(pos + 28);
                int nameLength = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                int extraLength = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                int commentLength = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                file.seek(pos + 42);
                long localHeader = Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));
                byte[] nameBytes = new byte[nameLength];
                file.readFully(nameBytes);
                if (new String(nameBytes, StandardCharsets.UTF_8).equals(name)) {
                    file.seek(localHeader + 26);
                    int localNameLength = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    int localExtraLength = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    return localHeader + 30 + localNameLength + localExtraLength;
                }
                pos += 46 + nameLength + extraLength + commentLength;
            }
        }
    }

}
