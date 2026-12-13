package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AarPackagingTest {

    private static final Set<String> R_PACKAGES = Set.of("com/example/lib", "androidx/core");

    @Test
    void isRClass_onlyRClassesOfGeneratedPackages() throws Exception {
        assertTrue(isRClass("com/example/lib/R.class"));
        assertTrue(isRClass("com/example/lib/R$string.class"));
        assertTrue(isRClass("androidx/core/R$id.class"));
        assertFalse(isRClass("com/example/lib/Router.class"));
        assertFalse(isRClass("com/example/lib/sub/R.class"));
        assertFalse(isRClass("com/example/other/R.class"));
        assertFalse(isRClass("R.class"));
    }

    @TempDir
    Path tempDir;

    @Test
    void stamps_changeWithTheFilesOfTheTree() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("classes/com/example"));
        Path file = Files.writeString(dir.resolve("A.class"), "a");
        Path root = tempDir.resolve("classes");
        String initial = stamps(root);
        assertEquals(initial, stamps(root));

        Files.setLastModifiedTime(file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 2000));
        String touched = stamps(root);
        assertNotEquals(initial, touched);

        Files.writeString(dir.resolve("B.class"), "b");
        String added = stamps(root);
        assertNotEquals(touched, added);

        assertEquals("none", stamps(tempDir.resolve("missing")));
        assertNotEquals("none", stamps(file));
    }

    private static String stamps(Path fileOrDir) throws Exception {
        return (String) Internals.invokeStatic("AndroidLibraryBuild", "stamps", fileOrDir);
    }

    private static boolean isRClass(String path) throws Exception {
        return (boolean) Internals.invokeStatic("AndroidLibraryBuild", "isRClass", path, R_PACKAGES);
    }

}
