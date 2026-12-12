package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RClassWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void write_symbolsOfRTxt_giveACompilableNonFinalRClass() throws Exception {
        Path rTxt = tempDir.resolve("R.txt");
        Files.writeString(rTxt, """
                int attr myColor 0x7f010000
                int color brand 0x7f020000
                int[] styleable MyView { 0x7f010000, 0x01010098 }
                int styleable MyView_myColor 0
                int styleable MyView_android_textColor 1
                """);
        Object writer = Internals.newInstance("RClassWriter");
        Internals.invoke(writer, "addSymbols", rTxt);
        Internals.invoke(writer, "addSymbol", "int color brand 0x7f020001");  // duplicate: first one kept

        Path sourceDir = tempDir.resolve("src");
        Path rJava = (Path) Internals.invoke(writer, "write", sourceDir, "com.example.lib");

        assertEquals(sourceDir.resolve("com/example/lib/R.java"), rJava);
        String source = Files.readString(rJava);
        assertTrue(source.contains("package com.example.lib;"), source);
        assertTrue(source.contains("public static int brand = 0x7f020000;"), source);
        assertTrue(source.contains("public static int[] MyView = { 0x7f010000, 0x01010098};"), source);
        assertTrue(source.contains("public static int MyView_android_textColor = 1;"), source);
        assertFalse(source.contains("final int"), "Fields must not be final, so that values are not inlined");

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int status = compiler.run(null, null, null, "-d", tempDir.resolve("classes").toString(), rJava.toString());
        assertEquals(0, status, "Generated R.java doesn't compile:\n" + source);
    }

    @Test
    void addSymbol_malformedLine_fails() throws Exception {
        Object writer = Internals.newInstance("RClassWriter");
        assertThrows(IllegalArgumentException.class, () -> Internals.invoke(writer, "addSymbol", "int color"));
    }

    @Test
    void transitiveSymbols_addTheSymbolsOfTheDependencies_once() throws Exception {
        Path rTxt = tempDir.resolve("R.txt");
        Files.writeString(rTxt, "int string own 0x7f010001\nint string shared 0x7f010002\n");
        Path dependency = tempDir.resolve("dep-R.txt");
        Files.writeString(dependency, "int string shared 0x7f020001\nint string dep 0x7f020002\n"
                + "int[] styleable View { 0x7f030001 }\nint styleable View_color 0\n");
        Internals.invokeStatic("AndroidLibraryBuild", "writeTransitiveSymbols", rTxt, java.util.List.of(dependency));
        assertEquals(java.util.List.of("int string own 0x7f010001", "int string shared 0x7f010002",
                "int string dep 0x7f020002", "int[] styleable View { 0x7f030001 }", "int styleable View_color 0"),
                Files.readAllLines(rTxt));
    }

}
