package _dev.test;

import dev.jeka.core.api.file.JkPathTree;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AarExtractionTest {

    private final String baseName = "com.example.jeka-test-" + System.nanoTime();

    @TempDir
    Path tempDir;

    @AfterEach
    void deleteExtractions() throws Exception {
        for (Path dir : extractions()) {
            JkPathTree.of(dir).deleteRoot();
        }
    }

    // Classpaths read from the resolution cache must not point to the classes of a former AAR of the build
    @Test
    void deleteOutdatedExtractions_keepsTheCurrentOne_andThoseOfOtherAars() throws Exception {
        Path aar = tempDir.resolve(baseName + ".aar");
        Path outdated = extract(writeAar(aar, "former"));
        Path other = extract(writeAar(tempDir.resolve(baseName + "-ui.aar"), "ui"));
        Path current = extract(writeAar(aar, "new content"));

        Internals.invokeStatic("AarArchive", "deleteOutdatedExtractions", aar);

        assertFalse(Files.exists(outdated));
        assertTrue(Files.exists(current));
        assertTrue(Files.exists(other));
    }

    // Two copies of a project, built at the same time: one must not delete the classes used by the other
    @Test
    void deleteOutdatedExtractions_keepsThoseOfAnotherCopyOfTheProject() throws Exception {
        Path aar = writeAar(Files.createDirectories(tempDir.resolve("project")).resolve(baseName + ".aar"), "same");
        Path copy = writeAar(Files.createDirectories(tempDir.resolve("copy")).resolve(baseName + ".aar"), "same");
        extract(aar);
        Path jarOfCopy = extract(copy);

        writeAar(aar, "changed");
        Path jar = extract(aar);
        Internals.invokeStatic("AarArchive", "deleteOutdatedExtractions", aar);

        assertTrue(Files.exists(jarOfCopy));
        assertTrue(Files.exists(jar));
        assertEquals(2, extractions().size());
    }

    // Else the dependency would be missing from the classpath, without any error
    @Test
    void extract_extractionDeletedMeanwhile_extractsAgain() throws Exception {
        Path aar = writeAar(tempDir.resolve(baseName + ".aar"), "content");
        Path jar = extract(aar);
        JkPathTree.of(jar.getParent()).deleteRoot();

        assertEquals(jar, extract(aar));
        assertTrue(Files.exists(jar));
    }

    // Returns the classes.jar of the extraction
    private static Path extract(Path aar) throws Exception {
        Object archive = Internals.invokeStatic("AarArchive", "extract", aar);
        return ((List<Path>) Internals.invoke(archive, "jars")).get(0);
    }

    private static Path writeAar(Path file, String classes) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("classes.jar"));
            zip.write(classes.getBytes());
        }
        return file;
    }

    private List<Path> extractions() throws Exception {
        Path cacheDir = (Path) Internals.invokeStatic("AarArchive", "cacheDir");
        if (!Files.isDirectory(cacheDir)) {
            return List.of();
        }
        try (Stream<Path> dirs = Files.list(cacheDir)) {
            return dirs.filter(dir -> dir.getFileName().toString().startsWith(baseName)).toList();
        }
    }

}
