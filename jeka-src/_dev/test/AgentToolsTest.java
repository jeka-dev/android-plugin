package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentToolsTest {

    @TempDir
    Path tempDir;

    @Test
    void viewBindings_generateFieldsForViewsWithIds_mergingConfigurations() throws Exception {
        write("layout/activity_main.xml", """
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                    <TextView android:id="@+id/title_text" />
                    <view class="com.example.CustomView" android:id="@+id/custom" />
                    <include layout="@layout/toolbar_bar" android:id="@+id/toolbar" />
                    <include layout="@layout/no_id" />
                    <Button />
                    <ViewStub android:id="@+id/stub" />
                </LinearLayout>
                """);
        write("layout-land/activity_main.xml", """
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                    <TextView android:id="@+id/title_text" />
                    <view class="com.example.CustomView" android:id="@+id/custom" />
                    <include layout="@layout/toolbar_bar" android:id="@+id/toolbar" />
                    <ViewStub android:id="@+id/stub" />
                    <ImageView android:id="@+id/land_only" />
                </LinearLayout>
                """);
        write("layout/toolbar_bar.xml", """
                <merge xmlns:android="http://schemas.android.com/apk/res/android">
                    <TextView android:id="@+id/label" />
                    <FrameLayout android:id="@android:id/content" />
                    <androidx.fragment.app.FragmentContainerView android:id="@+id/container" />
                    <fragment android:id="@+id/old_fragment" />
                </merge>
                """);
        // The id of the root view, replaced by an <include> with an id
        write("layout/header.xml", """
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
                    android:id="@+id/headerContainer">
                    <TextView android:id="@+id/headerTitle" />
                </LinearLayout>
                """);
        write("layout/ignored.xml", """
                <FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
                    xmlns:tools="http://schemas.android.com/tools" tools:viewBindingIgnore="true" />
                """);
        Path sourceDir = tempDir.resolve("src");
        assertEquals(3, Internals.invokeStatic("ViewBindings", "generate", tempDir.resolve("res"),
                "com.example", sourceDir));

        Path dir = sourceDir.resolve("com/example/databinding");
        String main = Files.readString(dir.resolve("ActivityMainBinding.java"));
        assertTrue(main.contains("public final class ActivityMainBinding implements androidx.viewbinding.ViewBinding"), main);
        assertTrue(main.contains("private final android.widget.LinearLayout rootView;"), main);
        assertTrue(main.contains("public final android.widget.TextView titleText;"), main);
        assertTrue(main.contains("public final com.example.CustomView custom;"), main);
        assertTrue(main.contains("public final ToolbarBarBinding toolbar;"), main);
        assertTrue(main.contains("public final android.view.ViewStub stub;"), main);
        assertTrue(main.contains("ToolbarBarBinding toolbar = ToolbarBarBinding.bind(toolbarView);"), main);
        // Only in layout-land: optional, not checked
        assertTrue(main.contains("public final android.widget.ImageView landOnly;"), main);
        assertFalse(main.contains("if (landOnly == null)"), main);
        assertTrue(main.contains("if (titleText == null)"), main);
        assertTrue(main.contains("inflater.inflate(R.layout.activity_main, parent, false)"), main);

        String toolbar = Files.readString(dir.resolve("ToolbarBarBinding.java"));
        assertTrue(toolbar.contains("private final android.view.View rootView;"), toolbar);
        // A platform id is bound too
        assertTrue(toolbar.contains("public final android.widget.FrameLayout content;"), toolbar);
        assertTrue(toolbar.contains("content = rootView.findViewById(android.R.id.content);"), toolbar);
        assertTrue(toolbar.contains("public final androidx.fragment.app.FragmentContainerView container;"), toolbar);
        assertFalse(toolbar.contains("oldFragment"), toolbar);
        assertTrue(toolbar.contains("inflate(android.view.LayoutInflater inflater, android.view.ViewGroup parent)"), toolbar);
        assertFalse(Files.exists(dir.resolve("IgnoredBinding.java")));
        String header = Files.readString(dir.resolve("HeaderBinding.java"));
        assertTrue(header.contains("android.widget.LinearLayout headerContainer = (android.widget.LinearLayout) rootView;"),
                header);
        assertTrue(header.contains("headerTitle = rootView.findViewById(R.id.headerTitle);"), header);
    }

    @Test
    void uiDumpSummary_listsTheViewsToActOn_withTheirCenter() throws Exception {
        String xml = """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <hierarchy rotation="0">
                  <node index="0" text="" resource-id="" class="android.widget.FrameLayout" content-desc=""
                        clickable="false" bounds="[0,0][1080,2400]">
                    <node index="0" text="Clicked 0 times" resource-id="" class="android.widget.TextView"
                          content-desc="" clickable="false" bounds="[100,200][500,260]" />
                    <node index="1" text="" resource-id="com.example:id/ok" class="android.widget.Button"
                          content-desc="Validate" clickable="true" bounds="[100,300][300,400]" />
                  </node>
                </hierarchy>
                """;
        @SuppressWarnings("unchecked")
        List<String> lines = (List<String>) Internals.invokeStatic("UiDumps", "summary", xml);
        assertEquals(List.of(
                "tap=300,230  TextView  text=\"Clicked 0 times\"",
                "tap=200,350  Button  desc=\"Validate\"  id=com.example:id/ok  clickable"), lines);
    }

    @Test
    void inputText_isEscapedForTheDeviceShell() throws Exception {
        assertEquals("hello%sworld", Internals.invokeStatic("Adb", "escapeInputText", "hello world"));
        assertEquals("a\\&b\\;c\\'d\\$e", Internals.invokeStatic("Adb", "escapeInputText", "a&b;c'd$e"));
    }

    @Test
    void ints_parseCoordinates() throws Exception {
        assertArrayEquals(new int[] {540, 1200}, (int[]) Internals.invokeStatic("AndroidKBean", "ints",
                "tap", " 540, 1200 ", 2, 2));
        assertArrayEquals(new int[] {1, 2, 3, 4, 500}, (int[]) Internals.invokeStatic("AndroidKBean", "ints",
                "swipe", "1,2,3,4,500", 4, 5));
        Exception e = assertThrows(IllegalArgumentException.class, () -> Internals.invokeStatic("AndroidKBean",
                "ints", "tap", "540", 2, 2));
        assertTrue(e.getMessage().contains("expected 2 comma-separated integers"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Internals.invokeStatic("AndroidKBean", "ints",
                "tap", "a,b", 2, 2));
    }

    private void write(String relPath, String content) throws Exception {
        Path file = tempDir.resolve("res").resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

}
