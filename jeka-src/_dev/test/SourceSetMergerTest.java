package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceSetMergerTest {

    @TempDir
    Path tempDir;

    @Test
    void mergeResources_overlayReplacesByResource_notByFile() throws Exception {
        write("main/res/values/strings.xml", """
                <resources><string name="title">Main</string><string name="kept">Kept</string></resources>""");
        write("main/res/values/colors.xml", """
                <resources><color name="brand">#000000</color></resources>""");
        write("main/res/drawable/icon.png", "png");
        write("main/res/layout/screen.xml", "<FrameLayout/>");
        // In another file than in main, and a drawable of another format
        write("play/res/values/play.xml", """
                <resources><string name="title">Play</string><item type="string" name="extra">Extra</item></resources>""");
        write("play/res/values/colors.xml", """
                <resources><color name="accent">#FFFFFF</color></resources>""");
        write("play/res/drawable/icon.xml", "<vector/>");
        Path target = tempDir.resolve("merged");

        Internals.invokeStatic("SourceSetMerger", "mergeResources",
                List.of(tempDir.resolve("main/res"), tempDir.resolve("play/res")), target);

        String strings = Files.readString(target.resolve("values/strings.xml"));
        assertFalse(strings.contains("Main"), strings);
        assertTrue(strings.contains("Kept"), strings);
        assertTrue(Files.readString(target.resolve("values/play.xml")).contains(">Play<"));
        // Same file name in both source sets: both kept
        assertTrue(Files.readString(target.resolve("values/colors.xml")).contains("brand"));
        assertTrue(Files.readString(target.resolve("values/play_colors.xml")).contains("accent"));
        assertFalse(Files.exists(target.resolve("drawable/icon.png")));
        assertTrue(Files.exists(target.resolve("drawable/icon.xml")));
        assertTrue(Files.exists(target.resolve("layout/screen.xml")));
    }

    @Test
    void mergeManifests_overlayElementsReplaceThoseOfSameName_orAreAdded() throws Exception {
        Path main = write("AndroidManifest.xml", """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example">
                    <uses-permission android:name="android.permission.INTERNET"/>
                    <application android:label="Main">
                        <service android:name=".Player" android:exported="false"/>
                    </application>
                </manifest>""");
        Path overlay = write("play/AndroidManifest.xml", """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <uses-permission android:name="android.permission.INTERNET"/>
                    <application android:allowBackup="true">
                        <service android:name=".Player" android:exported="true"/>
                        <receiver android:name="androidx.mediarouter.media.MediaTransferReceiver"/>
                    </application>
                </manifest>""");

        Internals.invokeStatic("SourceSetMerger", "mergeManifests", main, List.of(overlay));

        String merged = Files.readString(main);
        assertEquals(1, merged.split("android.permission.INTERNET", -1).length - 1, merged);
        assertTrue(merged.contains("android:label=\"Main\""), merged);
        assertTrue(merged.contains("android:allowBackup=\"true\""), merged);
        assertTrue(merged.contains("android:exported=\"true\""), merged);
        assertFalse(merged.contains("android:exported=\"false\""), merged);
        assertTrue(merged.contains("MediaTransferReceiver"), merged);
    }

    @Test
    void mergeAssets_overlayReplacesByPath() throws Exception {
        write("main/assets/a.txt", "main");
        write("main/assets/b.txt", "main");
        write("play/assets/a.txt", "play");
        Path target = tempDir.resolve("merged-assets");
        Internals.invokeStatic("SourceSetMerger", "mergeAssets",
                List.of(tempDir.resolve("main/assets"), tempDir.resolve("play/assets")), target);
        assertEquals("play", Files.readString(target.resolve("a.txt")));
        assertEquals("main", Files.readString(target.resolve("b.txt")));
    }

    private Path write(String relativePath, String content) throws Exception {
        Path file = tempDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

}
