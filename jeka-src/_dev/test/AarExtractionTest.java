package _dev.test;

import dev.jeka.core.api.file.JkPathFile;
import dev.jeka.core.api.file.JkPathTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AarExtractionTest {

    @TempDir
    Path tempDir;

    // Classpaths read from the resolution cache must not point to the classes of a former AAR of the build
    @Test
    void deleteOutdatedExtractions_keepsTheCurrentOne_andThoseOfOtherAars() throws Exception {
        String baseName = "com.example.jeka-test-" + System.nanoTime();
        Path aar = Files.writeString(tempDir.resolve(baseName + ".aar"), "aar content");
        String sha1 = JkPathFile.of(aar).getChecksum("SHA-1").substring(0, 12);
        Path cacheDir = (Path) Internals.invokeStatic("AarArchive", "cacheDir");
        Path current = Files.createDirectories(cacheDir.resolve(baseName + "-" + sha1));
        Path outdated = Files.createDirectories(cacheDir.resolve(baseName + "-0123456789ab"));
        Path otherAar = Files.createDirectories(cacheDir.resolve(baseName + "-ui-0123456789ab"));
        try {
            Internals.invokeStatic("AarArchive", "deleteOutdatedExtractions", aar);

            assertTrue(Files.isDirectory(current));
            assertFalse(Files.exists(outdated));
            assertTrue(Files.isDirectory(otherAar));
        } finally {
            for (Path dir : new Path[] {current, outdated, otherAar}) {
                if (Files.exists(dir)) {
                    JkPathTree.of(dir).deleteRoot();
                }
            }
        }
    }

}
