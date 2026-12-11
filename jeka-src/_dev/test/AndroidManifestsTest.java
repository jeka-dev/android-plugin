package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AndroidManifestsTest {

    @TempDir
    Path tempDir;

    @Test
    void processLibraryManifest_setsNamespaceAndMinSdk_andKeepsTheRest() throws Exception {
        Path source = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(source, """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="old.pkg">
                    <uses-sdk android:minSdkVersion="16" android:targetSdkVersion="30" />
                    <uses-permission android:name="android.permission.INTERNET" />
                </manifest>
                """);
        Path target = tempDir.resolve("out/AndroidManifest.xml");

        Internals.invokeStatic("AndroidManifests", "processLibraryManifest", source, "com.example.lib", 24, target);

        String manifest = Files.readString(target);
        assertTrue(manifest.contains("package=\"com.example.lib\""), manifest);
        assertEquals(1, manifest.split("<uses-sdk", -1).length - 1, manifest);
        assertTrue(manifest.contains("android:minSdkVersion=\"24\""), manifest);
        assertFalse(manifest.contains("targetSdkVersion"), manifest);
        assertTrue(manifest.contains("android.permission.INTERNET"), manifest);
        assertTrue(manifest.indexOf("<uses-sdk") < manifest.indexOf("<uses-permission"), manifest);
        assertEquals("com.example.lib", Internals.invokeStatic("AndroidManifests", "packageOf", target));
    }

    @Test
    void processLibraryManifest_withoutSourceManifest_writesAMinimalOne() throws Exception {
        Path target = tempDir.resolve("AndroidManifest.xml");

        Internals.invokeStatic("AndroidManifests", "processLibraryManifest", tempDir.resolve("missing.xml"),
                "com.example.lib", 21, target);

        String manifest = Files.readString(target);
        assertTrue(manifest.contains("xmlns:android=\"http://schemas.android.com/apk/res/android\""), manifest);
        assertTrue(manifest.contains("android:minSdkVersion=\"21\""), manifest);
        assertEquals("com.example.lib", Internals.invokeStatic("AndroidManifests", "packageOf", target));
    }

    @Test
    void packageOf_missingFileOrAttribute_isNull() throws Exception {
        Path noPackage = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(noPackage, "<manifest/>");
        assertNull(Internals.invokeStatic("AndroidManifests", "packageOf", noPackage));
        assertNull(Internals.invokeStatic("AndroidManifests", "packageOf", tempDir.resolve("missing.xml")));
    }

}
