package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

class ResourceSymbolsTest {

    @TempDir
    Path tempDir;

    @Test
    void writeRTxt_declaresTheSymbolsOfTheFilesAndValues() throws Exception {
        Path res = tempDir.resolve("res");
        write(res.resolve("values/values.xml"), """
                <resources xmlns:tools="http://schemas.android.com/tools">
                    <string name="app_name">App</string>
                    <plurals name="songs"><item quantity="one">%d song</item></plurals>
                    <string-array name="planets"><item>Earth</item></string-array>
                    <style name="Theme.App" parent="Theme.AppCompat"><item name="android:id">@+id/from_style</item></style>
                    <item type="id" name="declared_id"/>
                    <item name="ratio" format="float" type="dimen">1.5</item>
                    <attr name="mode"><enum name="fast" value="0"/><enum name="slow" value="1"/></attr>
                    <declare-styleable name="Gauge">
                        <attr name="android:textColor"/>
                        <attr name="mode"/>
                        <attr name="maxValue" format="integer"/>
                    </declare-styleable>
                    <public type="string" name="app_name"/>
                    <eat-comment/>
                </resources>
                """);
        write(res.resolve("values-fr/strings.xml"), """
                <resources><string name="app_name">Appli</string><string name="only_in_french">Oui</string></resources>
                """);
        write(res.resolve("values-tv/strings.xml"), """
                <resources><string name="tv_only">TV</string></resources>
                """);
        write(res.resolve("layout/activity_main.xml"), """
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android" android:id="@+id/root">
                    <TextView android:id="@+id/title.text"/>
                    <TextView android:id="@id/root" android:layout_below="@+android:id/empty"/>
                </LinearLayout>
                """);
        write(res.resolve("drawable-hdpi/button_bg.9.png"), "png");
        write(res.resolve("raw/data.xml"), "<x id=\"@+id/not_an_id\"/>");

        Set<String> lines = rTxt(res);
        for (String expected : List.of("int string app_name", "int plurals songs", "int array planets",
                "int style Theme_App", "int id from_style", "int id declared_id", "int dimen ratio",
                "int attr mode", "int id fast", "int id slow", "int attr maxValue", "int[] styleable Gauge",
                "int styleable Gauge_android_textColor", "int styleable Gauge_maxValue", "int styleable Gauge_mode",
                "int string tv_only", "int layout activity_main", "int id root", "int id title_text",
                "int drawable button_bg", "int raw data")) {
            assertTrue(lines.contains(expected), expected + " in " + lines);
        }
        for (String unexpected : List.of("int string only_in_french", "int id not_an_id", "int id empty",
                "int attr android_textColor", "int attr textColor")) {
            assertFalse(lines.contains(unexpected), unexpected + " in " + lines);
        }
    }

    @Test
    void writeRTxt_writesAsAapt2MergeOnly() throws Exception {
        Path res = tempDir.resolve("res");
        write(res.resolve("values/attrs.xml"), """
                <resources>
                    <declare-styleable name="Gauge">
                        <attr name="maxValue" format="integer"/>
                        <attr name="android:textColor"/>
                    </declare-styleable>
                </resources>
                """);
        // Types and names sorted, values 0, the attributes of other packages indexed after the others
        assertEquals(List.of(
                "int attr maxValue 0x00000000",
                "int[] styleable Gauge { 0x00000000, 0x00000000 }",
                "int styleable Gauge_maxValue 0",
                "int styleable Gauge_android_textColor 1"), Files.readAllLines(writeRTxt(res)));
    }

    @Test
    void writeRTxt_indexesWithoutFieldTheAttributesNotDeclaredInTheLibrary() throws Exception {
        Path res = tempDir.resolve("res");
        write(res.resolve("values/attrs.xml"), """
                <resources>
                    <declare-styleable name="BackgroundStyle">
                        <attr name="android:selectableItemBackground"/>
                        <attr name="selectableItemBackground"/>
                    </declare-styleable>
                    <macro name="m3_color">@color/x</macro>
                </resources>
                """);
        // As aapt2 links the library alone: the attribute without format, declared elsewhere, has no field
        assertEquals(List.of(
                "int[] styleable BackgroundStyle { 0x00000000, 0x00000000 }",
                "int styleable BackgroundStyle_android_selectableItemBackground 1"), Files.readAllLines(writeRTxt(res)));
    }

    @Test
    void hasLocale_tellsLanguagesFromOtherQualifiers() throws Exception {
        for (String dir : List.of("values-fr", "values-zh-rTW", "values-b+sr+Latn", "values-en-rGB-v21", "values-fil")) {
            assertTrue(hasLocale(dir), dir);
        }
        for (String dir : List.of("values", "values-v21", "values-tv", "values-car", "values-night", "values-land",
                "values-sw600dp", "drawable-hdpi")) {
            assertFalse(hasLocale(dir), dir);
        }
    }

    private Path writeRTxt(Path res) throws Exception {
        Object symbols = Internals.invokeStatic("ResourceSymbols", "read", List.of(res));
        Path rTxt = tempDir.resolve("R.txt");
        Internals.invoke(symbols, "writeRTxt", rTxt);
        return rTxt;
    }

    // The lines of the R.txt without their value
    private Set<String> rTxt(Path res) throws Exception {
        Set<String> result = new TreeSet<>();
        for (String line : Files.readAllLines(writeRTxt(res))) {
            String[] parts = line.split(" ", 4);
            result.add(parts[0] + " " + parts[1] + " " + parts[2]);
        }
        return result;
    }

    private static boolean hasLocale(String dir) throws Exception {
        return (boolean) Internals.invokeStatic("ResourceSymbols", "hasLocale", dir);
    }

    private static void write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

}
