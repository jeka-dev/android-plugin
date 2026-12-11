package _dev.test;

import org.junit.jupiter.api.Test;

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

    private static boolean isRClass(String path) throws Exception {
        return (boolean) Internals.invokeStatic("AndroidLibraryBuild", "isRClass", path, R_PACKAGES);
    }

}
