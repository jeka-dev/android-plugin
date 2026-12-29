package _dev.test;

import dev.jeka.plugins.android.JkFlavorOptions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VariantsTest {

    @Test
    void select_withoutFlavor_givesTheBuildTypeOnly() throws Exception {
        Object variant = select(Map.of(), null, null, "debug");
        assertEquals("debug", Internals.invoke(variant, "name"));
        assertEquals(List.of("debug", "main"), Internals.invoke(variant, "sourceSets"));
        Exception e = assertThrows(IllegalStateException.class, () -> select(Map.of(), null, "free", "debug"));
        assertTrue(e.getMessage().contains("no flavor is declared"), e.getMessage());
    }

    @Test
    void select_singleDimension_defaultsToTheFirstFlavor() throws Exception {
        Map<String, JkFlavorOptions> flavors = new LinkedHashMap<>();
        flavors.put("free", flavor(null, ".free"));
        flavors.put("paid", flavor(null, null));
        Object variant = select(flavors, null, null, "release");
        assertEquals("freeRelease", Internals.invoke(variant, "name"));
        assertEquals(List.of("freeRelease", "release", "free", "main"), Internals.invoke(variant, "sourceSets"));
        assertEquals("paidDebug", Internals.invoke(select(flavors, null, " paid ", "debug"), "name"));
        Exception e = assertThrows(IllegalStateException.class, () -> select(flavors, null, "gold", "debug"));
        assertTrue(e.getMessage().contains("Unknown flavor 'gold'"), e.getMessage());
        e = assertThrows(IllegalStateException.class, () -> select(flavors, null, "free,paid", "debug"));
        assertTrue(e.getMessage().contains("several flavors"), e.getMessage());
    }

    @Test
    void select_twoDimensions_combinesTheFlavors() throws Exception {
        Map<String, JkFlavorOptions> flavors = new LinkedHashMap<>();
        flavors.put("free", flavor("tier", ".free"));
        flavors.put("paid", flavor("tier", ".paid"));
        flavors.put("prod", flavor("env", null));
        flavors.put("staging", flavor("env", ".staging"));
        Object variant = select(flavors, "tier, env", "staging,paid", "debug");
        assertEquals("paidStagingDebug", Internals.invoke(variant, "name"));
        assertEquals(List.of("paidStagingDebug", "debug", "paidStaging", "paid", "staging", "main"),
                Internals.invoke(variant, "sourceSets"));
        java.util.function.Function<JkFlavorOptions, String> suffix = options -> options.applicationIdSuffix;
        assertEquals(".paid.staging", Internals.invoke(variant, "flavorSuffix", suffix));

        Exception e = assertThrows(IllegalStateException.class, () -> select(
                Map.of("free", flavor(null, null), "prod", flavor("env", null)), "tier,env", null, "debug"));
        assertTrue(e.getMessage().contains("has no dimension"), e.getMessage());
        e = assertThrows(IllegalStateException.class, () -> select(
                Map.of("free", flavor("other", null)), "tier", null, "debug"));
        assertTrue(e.getMessage().contains("not in @android.flavorDimensions"), e.getMessage());

        assertEquals(List.of("freeProdDebug", "freeProdRelease", "freeStagingDebug", "freeStagingRelease",
                        "paidProdDebug", "paidProdRelease", "paidStagingDebug", "paidStagingRelease"),
                Internals.invokeStatic("Variants", "all", flavors, "tier,env", List.of("debug", "release")));
    }

    @Test
    void combinations_keepsThoseWithTheSelectedFlavors() throws Exception {
        Map<String, JkFlavorOptions> flavors = new LinkedHashMap<>();
        flavors.put("free", flavor("tier", null));
        flavors.put("paid", flavor("tier", null));
        flavors.put("prod", flavor("env", null));
        flavors.put("staging", flavor("env", null));
        assertEquals(4, ((List<?>) Internals.invokeStatic("Variants", "combinations", flavors, "tier,env", null)).size());
        assertEquals(List.of(List.of("free", "staging"), List.of("paid", "staging")),
                Internals.invokeStatic("Variants", "combinations", flavors, "tier,env", " staging "));
        assertEquals(List.of(List.of()), Internals.invokeStatic("Variants", "combinations", Map.of(), null, null));
    }

    @Test
    void userOptions_areThoseOfTheCommandLine() throws Exception {
        assertEquals(List.of("-D@android.sdkHome=/opt/sdk", "-Dmy.prop="), Internals.invokeStatic("VariantBuilds",
                "userOptions", Map.of("@android.sdkHome", "/opt/sdk", "my.prop", "", "java.version", "21",
                        "jeka.current.basedir", "/a", "user.home", "/root")));
    }

    private static Object select(Map<String, JkFlavorOptions> flavors, String dimensions, String selection,
                                 String buildType) throws Exception {
        return Internals.invokeStatic("Variants", "select", flavors, dimensions, selection, buildType);
    }

    private static JkFlavorOptions flavor(String dimension, String applicationIdSuffix) {
        JkFlavorOptions result = new JkFlavorOptions();
        result.dimension = dimension;
        result.applicationIdSuffix = applicationIdSuffix;
        return result;
    }

}
