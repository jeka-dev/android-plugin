package _dev.test;

import dev.jeka.core.api.utils.JkUtilsPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RClassCacheTest {

    private static final String SYMBOLS = """
            int string app_name 0x7f010001
            int[] styleable Toolbar { 0x7f020001, 0x01010098 }
            int styleable Toolbar_title 0
            """;

    @TempDir
    Path tempDir;

    @Test
    void classFiles_ofAnExtractedAar_areGeneratedOnceThenRead() throws Exception {
        Path aarDir = extractedAar();
        try {
            Path rTxt = Files.writeString(aarDir.resolve("R.txt"), SYMBOLS);
            Map<?, ?> generated = classFiles("com.example.lib", rTxt);
            String key = (String) Internals.invokeStatic("RClassCache", "key", "com.example.lib", List.of(rTxt));
            Path cached = cacheDir().resolve(key + ".jar");
            assertTrue(Files.isRegularFile(cached));

            // Read from the cache: the symbols are not read again
            Files.delete(rTxt);
            Map<?, ?> read = classFiles("com.example.lib", rTxt);
            assertEquals(generated.keySet(), read.keySet());
            for (Object name : generated.keySet()) {
                assertArrayEquals((byte[]) generated.get(name), (byte[]) read.get(name), name.toString());
            }
            Files.delete(cached);
        } finally {
            JkUtilsPath.deleteQuietly(aarDir, false);
        }
    }

    @Test
    void key_dependsOnThePackageAndTheAars() throws Exception {
        Path aarDir = extractedAar();
        Path otherAarDir = extractedAar();
        try {
            Path rTxt = aarDir.resolve("R.txt");
            Path otherRTxt = otherAarDir.resolve("R.txt");
            String key = key("com.example.lib", rTxt);
            assertEquals(key, key("com.example.lib", rTxt));
            assertNotEquals(key, key("com.example.other", rTxt));
            assertNotEquals(key, key("com.example.lib", otherRTxt));
            assertNotEquals(key("com.example.lib", rTxt, otherRTxt), key("com.example.lib", otherRTxt, rTxt));
        } finally {
            JkUtilsPath.deleteQuietly(aarDir, false);
            JkUtilsPath.deleteQuietly(otherAarDir, false);
        }
    }

    @Test
    void classFiles_outsideExtractedAars_areGeneratedWithoutCache() throws Exception {
        Path rTxt = Files.writeString(tempDir.resolve("R.txt"), SYMBOLS);
        assertNull(key("com.example.lib", rTxt));
        Map<?, ?> classFiles = classFiles("com.example.lib", rTxt);
        assertTrue(classFiles.containsKey("com/example/lib/R$string.class"));
        assertTrue(classFiles.containsKey("com/example/lib/R$styleable.class"));
    }

    // A folder as those of the extracted AARs, named after the checksum of their AAR
    private static Path extractedAar() throws Exception {
        Path cacheDir = (Path) Internals.invokeStatic("AarArchive", "cacheDir");
        String sha1 = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return Files.createDirectories(cacheDir.resolve("r-cache-test-" + sha1));
    }

    private static Path cacheDir() throws Exception {
        return (Path) Internals.invokeStatic("RClassCache", "cacheDir");
    }

    private static Map<?, ?> classFiles(String packageName, Path... rTxts) throws Exception {
        return (Map<?, ?>) Internals.invokeStatic("RClassCache", "classFiles", packageName, List.of(rTxts));
    }

    private static String key(String packageName, Path... rTxts) throws Exception {
        return (String) Internals.invokeStatic("RClassCache", "key", packageName, List.of(rTxts));
    }

}
