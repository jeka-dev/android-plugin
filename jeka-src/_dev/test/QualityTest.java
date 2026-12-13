package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QualityTest {

    @TempDir
    Path tempDir;

    private static final String RAW = """
            INSTRUMENTATION_STATUS: class=com.example.ATest
            INSTRUMENTATION_STATUS: current=1
            INSTRUMENTATION_STATUS: id=AndroidJUnitRunner
            INSTRUMENTATION_STATUS: numtests=3
            INSTRUMENTATION_STATUS: stream=
            com.example.ATest:
            INSTRUMENTATION_STATUS: test=ok
            INSTRUMENTATION_STATUS_CODE: 1
            INSTRUMENTATION_STATUS: class=com.example.ATest
            INSTRUMENTATION_STATUS: test=ok
            INSTRUMENTATION_STATUS_CODE: 0
            INSTRUMENTATION_STATUS: class=com.example.ATest
            INSTRUMENTATION_STATUS: test=fails
            INSTRUMENTATION_STATUS_CODE: 1
            INSTRUMENTATION_STATUS: class=com.example.ATest
            INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: boom
            \tat com.example.ATest.fails(ATest.java:12)
            INSTRUMENTATION_STATUS: test=fails
            INSTRUMENTATION_STATUS_CODE: -2
            INSTRUMENTATION_STATUS: class=com.example.ATest
            INSTRUMENTATION_STATUS: test=ignored
            INSTRUMENTATION_STATUS_CODE: -3
            INSTRUMENTATION_RESULT: stream=

            Time: 0.4
            There was 1 failure:
            INSTRUMENTATION_CODE: -1
            """;

    @Test
    void parseInstrumentation_readsEachTestAndTheStacks() throws Exception {
        Object results = Internals.invokeStatic("InstrumentedTests", "parse", RAW);
        List<?> tests = (List<?>) Internals.invoke(results, "tests");
        assertEquals(3, tests.size());
        assertEquals("com.example.ATest.ok", Internals.invoke(tests.get(0), "name"));
        assertEquals("PASSED", Internals.invoke(tests.get(0), "status").toString());
        assertEquals("FAILED", Internals.invoke(tests.get(1), "status").toString());
        assertTrue(((String) Internals.invoke(tests.get(1), "stack")).contains("ATest.java:12"));
        assertEquals("IGNORED", Internals.invoke(tests.get(2), "status").toString());
        assertEquals(true, Internals.invoke(results, "completed"));
        assertEquals(false, Internals.invoke(results, "success"));
        String report = (String) Internals.invokeStatic("InstrumentedTests", "format", results);
        assertTrue(report.contains("FAILED com.example.ATest.fails\n    java.lang.AssertionError: boom"), report);
        assertTrue(report.endsWith("Instrumented tests: 3 run, 1 failed, 1 skipped\n"), report);
    }

    @Test
    void parseInstrumentation_reportsACrash() throws Exception {
        Object results = Internals.invokeStatic("InstrumentedTests", "parse", """
                INSTRUMENTATION_RESULT: shortMsg=Process crashed.
                INSTRUMENTATION_CODE: 0
                """);
        assertEquals(false, Internals.invoke(results, "completed"));
        String report = (String) Internals.invokeStatic("InstrumentedTests", "format", results);
        assertTrue(report.contains("The run did not complete: Process crashed."), report);
    }

    @Test
    void imageDiff_countsTheDifferentPixels_andDrawsThem() throws Exception {
        Path expected = image("expected.png", 10, 10, 0xFFFFFF, -1, 0);
        Path same = image("same.png", 10, 10, 0xFFFFFF, -1, 0);
        Path close = image("close.png", 10, 10, 0xFAFAFA, -1, 0);
        Path changed = image("changed.png", 10, 10, 0xFFFFFF, 3, 0x000000);
        Path other = image("other.png", 5, 10, 0xFFFFFF, -1, 0);
        Path diffFile = tempDir.resolve("diff/diff.png");

        assertEquals(0L, Internals.invoke(Internals.invokeStatic("ImageDiffs", "compare", expected, same, 0,
                diffFile), "differentPixels"));
        assertEquals(0L, Internals.invoke(Internals.invokeStatic("ImageDiffs", "compare", expected, close, 8,
                diffFile), "differentPixels"));
        assertFalse(Files.exists(diffFile));
        Object diff = Internals.invokeStatic("ImageDiffs", "compare", expected, changed, 8, diffFile);
        assertEquals(10L, Internals.invoke(diff, "differentPixels"));
        assertEquals(10.0, (double) Internals.invoke(diff, "percent"), 0.001);
        assertEquals(0xFF0000, ImageIO.read(diffFile.toFile()).getRGB(3, 5) & 0xFFFFFF);
        assertEquals(false, Internals.invoke(Internals.invokeStatic("ImageDiffs", "compare", expected, other, 8,
                null), "sameSize"));
    }

    @Test
    void lintDescriptor_describesTheModule() throws Exception {
        Path base = tempDir.resolve("app");
        Files.createDirectories(base.resolve("src/main/java"));
        Files.createDirectories(base.resolve("src/main/res"));
        Files.createDirectories(base.resolve("src/free/res"));
        Files.createDirectories(base.resolve("src/test/java"));
        Path mainSource = Files.writeString(Files.createDirectories(base.resolve("src/main/java/com/example"))
                .resolve("Main.java"), "package com.example; class Main {}");
        Path kotlinSource = Files.writeString(Files.createDirectories(base.resolve("src/main/kotlin"))
                .resolve("Util.kt"), "fun util() = 1");
        Path testSource = Files.writeString(base.resolve("src/test/java/MainTest.java"), "class MainTest {}");
        Files.writeString(base.resolve("src/main/java/com/example/notes.txt"), "not a source");
        Files.writeString(base.resolve("src/main/AndroidManifest.xml"), "<manifest/>");
        Path classes = Files.createDirectories(base.resolve("out/classes"));
        Path jar = Files.writeString(tempDir.resolve("lib.jar"), "x");
        String xml = (String) Internals.invokeStatic("Lint", "descriptor", tempDir.resolve("sdk"), base, "app",
                "com.example", false, "36", null, "17", List.of(base.resolve("src/main"), base.resolve("src/free")),
                null, classes, List.of(), List.of(jar), false);
        assertTrue(xml.contains("<module name=\"app\" package=\"com.example\" android=\"true\" library=\"false\" "
                + "compile-sdk-version=\"36\" javaLanguage=\"17\">"), xml);
        assertTrue(xml.contains("<manifest file=\"" + base.resolve("src/main/AndroidManifest.xml")), xml);
        // Lint ignores a <src> pointing to a directory: one entry per source file
        assertTrue(xml.contains("<src file=\"" + mainSource + "\"/>"), xml);
        assertTrue(xml.contains("<src file=\"" + kotlinSource + "\"/>"), xml);
        assertFalse(xml.contains("notes.txt"), xml);
        assertFalse(xml.contains("<src file=\"" + base.resolve("src/main/java") + "\""), xml);
        assertTrue(xml.contains("<resource file=\"" + base.resolve("src/free/res") + "\"/>"), xml);
        assertTrue(xml.contains("<src file=\"" + testSource + "\" test=\"true\"/>"), xml);
        assertTrue(xml.contains("<classes dir=\"" + classes + "\"/>"), xml);
        assertTrue(xml.contains("<classpath jar=\"" + jar + "\"/>"), xml);
        assertFalse(xml.contains("desugar="), xml);
        String desugared = (String) Internals.invokeStatic("Lint", "descriptor", tempDir.resolve("sdk"), base, "app",
                "com.example", false, "36", null, "17", List.of(base.resolve("src/main")), null, classes, List.of(),
                List.of(), true);
        assertTrue(desugared.contains(" desugar=\"LAMBDAS,METHOD_REFERENCES,TYPE_ANNOTATIONS,INTERFACE_METHODS,"
                + "TRY_WITH_RESOURCES,JAVA_8_LIBRARY\">"), desugared);
        assertEquals("1 error, 2 warnings", Internals.invokeStatic("Lint", "summary", "a\n\n1 error, 2 warnings\n"));
    }

    private Path image(String name, int width, int height, int color, int diffColumn, int diffColor)
            throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, x == diffColumn ? diffColor : color);
            }
        }
        Path file = tempDir.resolve(name);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    @Test
    void lintManifest_hasTheNamespaceAsPackage_notTheApplicationId() throws Exception {
        String merged = "<manifest xmlns:android=\"x\" package=\"com.example.debug\">\n"
                + "<application android:name=\"com.example.App\"/></manifest>";
        assertEquals("<manifest xmlns:android=\"x\" package=\"com.example\">\n"
                        + "<application android:name=\"com.example.App\"/></manifest>",
                Internals.invokeStatic("Lint", "withPackage", merged, "com.example"));
    }

    @Test
    void disabledChecks_addTheRequestedOnes_toTheDefaultOnes_once() throws Exception {
        assertEquals(java.util.List.of("MissingVersion", "GradleDependency", "AndroidGradlePluginVersion", "CheckResult"),
                Internals.invokeStatic("Lint", "disabledChecks", java.util.List.of("CheckResult", "GradleDependency")));
    }

}
