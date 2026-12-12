package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RClassWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void writeClasses_symbolsOfRTxt_giveNonFinalRClassesToCompileAgainst() throws Exception {
        Path rTxt = tempDir.resolve("R.txt");
        Files.writeString(rTxt, """
                int attr myColor 0x7f010000
                int color brand 0x7f020000
                int[] styleable MyView { 0x7f010000, 0x01010098 }
                int styleable MyView_myColor 0
                int styleable MyView_android_textColor 1
                int[] styleable Empty {  }
                """);
        Object writer = Internals.newInstance("RClassWriter");
        Internals.invoke(writer, "addSymbols", rTxt);
        Internals.invoke(writer, "addSymbol", "int color brand 0x7f020001");  // duplicate: first one kept
        Path classDir = tempDir.resolve("r-classes");
        Path rClass = (Path) Internals.invoke(writer, "writeClasses", classDir, "com.example.lib");
        assertEquals(classDir.resolve("com/example/lib/R.class"), rClass);

        // Code using R.color.brand compiles against the class files, and reads the values
        Path source = tempDir.resolve("src/com/example/lib/Use.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
                package com.example.lib;
                public class Use {
                    public static int[] values() {
                        return new int[] {R.color.brand, R.styleable.MyView[1], R.styleable.MyView_android_textColor,
                                R.styleable.Empty.length};
                    }
                }
                """);
        Path classes = tempDir.resolve("classes");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int status = compiler.run(null, null, null, "-d", classes.toString(), "-cp", classDir.toString(),
                source.toString());
        assertEquals(0, status, "Doesn't compile against the R class files");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL(), classDir.toUri().toURL()},
                null)) {
            Object values = loader.loadClass("com.example.lib.Use").getMethod("values").invoke(null);
            assertArrayEquals(new int[] {0x7f020000, 0x01010098, 1, 0}, (int[]) values);
            Field brand = loader.loadClass("com.example.lib.R$color").getField("brand");
            assertFalse(Modifier.isFinal(brand.getModifiers()), "Fields must not be final, so that values are not inlined");
        }
    }

    @Test
    void writeClasses_manyResources_splitsTheInitialization() throws Exception {
        // Beyond the 64 KB of code of a method
        Object writer = Internals.newInstance("RClassWriter");
        int count = 15_000;
        for (int i = 0; i < count; i++) {
            Internals.invoke(writer, "addSymbol", "int string s" + i + " 0x" + Integer.toHexString(0x7f0e0000 + i));
        }
        Internals.invoke(writer, "addSymbol", "int[] styleable Big { " + "0x7f010000, ".repeat(2000) + "0x7f010001 }");
        Path classDir = tempDir.resolve("r-classes");
        Internals.invoke(writer, "writeClasses", classDir, "com.example");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classDir.toUri().toURL()}, null)) {
            Class<?> strings = loader.loadClass("com.example.R$string");
            assertEquals(0x7f0e0000 + count - 1, strings.getField("s" + (count - 1)).getInt(null));
            int[] big = (int[]) loader.loadClass("com.example.R$styleable").getField("Big").get(null);
            assertEquals(2001, big.length);
            assertEquals(0x7f010001, big[2000]);
            // The nested classes are found from the R class, as javac does
            assertEquals(2, loader.loadClass("com.example.R").getDeclaredClasses().length);
        }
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

    @Test
    void writeJar_holdsTheClasses_andIsLeftAsIsWhenUnchanged() throws Exception {
        Object writer = Internals.newInstance("RClassWriter");
        Internals.invoke(writer, "addSymbol", "int string title 0x7f0e0001");
        @SuppressWarnings("unchecked")
        java.util.Map<String, byte[]> classFiles = (java.util.Map<String, byte[]>) Internals.invoke(writer,
                "classFiles", "com.example");
        Path jar = tempDir.resolve("r-classes.jar");
        Internals.invokeStatic("RClassWriter", "writeJar", jar, classFiles);
        java.nio.file.attribute.FileTime written = java.nio.file.attribute.FileTime.fromMillis(1_000_000L);
        Files.setLastModifiedTime(jar, written);
        Internals.invokeStatic("RClassWriter", "writeJar", jar, classFiles);
        assertEquals(written, Files.getLastModifiedTime(jar), "An unchanged jar must not be written again");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            assertEquals(0x7f0e0001, loader.loadClass("com.example.R$string").getField("title").getInt(null));
        }
    }

}
