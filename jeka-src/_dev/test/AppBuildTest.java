package _dev.test;

import dev.jeka.core.api.depmanagement.JkVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AppBuildTest {

    @TempDir
    Path tempDir;

    @Test
    void processAppManifest_expandsRelativeClassNames_andRemovesUsesSdk() throws Exception {
        Path source = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(source, """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <uses-sdk android:minSdkVersion="16" />
                    <application android:name=".App" android:label="x">
                        <activity android:name=".MainActivity" android:parentActivityName="Home" />
                        <activity android:name="org.other.Activity" />
                        <service android:name=".sync.SyncService" />
                        <meta-data android:name="key.not.a.class" android:value="v" />
                    </application>
                </manifest>
                """);
        Path target = tempDir.resolve("out/AndroidManifest.xml");

        Internals.invokeStatic("AndroidManifests", "processAppManifest", source, "com.example.app", target);

        String manifest = Files.readString(target);
        assertTrue(manifest.contains("package=\"com.example.app\""), manifest);
        assertFalse(manifest.contains("uses-sdk"), manifest);
        assertTrue(manifest.contains("android:name=\"com.example.app.App\""), manifest);
        assertTrue(manifest.contains("android:name=\"com.example.app.MainActivity\""), manifest);
        assertTrue(manifest.contains("android:parentActivityName=\"com.example.app.Home\""), manifest);
        assertTrue(manifest.contains("android:name=\"org.other.Activity\""), manifest);
        assertTrue(manifest.contains("android:name=\"com.example.app.sync.SyncService\""), manifest);
        assertTrue(manifest.contains("android:name=\"key.not.a.class\""), manifest);
    }

    @Test
    void processAppManifest_withoutManifest_fails() {
        Exception e = assertThrows(IllegalStateException.class, () -> Internals.invokeStatic("AndroidManifests",
                "processAppManifest", tempDir.resolve("missing.xml"), "com.example.app", tempDir.resolve("o.xml")));
        assertTrue(e.getMessage().contains("No Android manifest found"), e.getMessage());
    }

    @Test
    void launcherActivity_findsTheMainLauncherActivity() throws Exception {
        Path manifest = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(manifest, """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.example.app">
                    <application>
                        <activity android:name="com.example.app.Settings">
                            <intent-filter><action android:name="android.intent.action.MAIN" /></intent-filter>
                        </activity>
                        <activity android:name="com.example.app.Disabled" android:enabled="false">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                        <activity android:name="com.example.app.Main">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
                """);
        assertEquals("com.example.app.Main", Internals.invokeStatic("AndroidManifests", "launcherActivity", manifest));

        Files.writeString(manifest, """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android"><application /></manifest>
                """);
        assertNull(Internals.invokeStatic("AndroidManifests", "launcherActivity", manifest));
    }

    @Test
    void librariesWithUnresolvedReferences_namesTheAarsOfTheErrors() throws Exception {
        String messages = """
                /home/u/.jeka/cache/android/aars/com.example.lib-5cbba8af8c1e/res/values/strings.xml:3: error: \
                resource string/missing (aka com.example.app:string/missing) not found.
                C:\\Users\\u\\.jeka\\cache\\android\\aars\\other-lib-0123456789ab\\res\\layout\\a.xml:2: error: \
                resource id/x not found.
                /home/u/.jeka/cache/android/aars/com.example.lib-5cbba8af8c1e/res/layout/b.xml:9: error: \
                resource drawable/y not found.
                error: failed linking references.
                """;
        assertEquals("com.example.lib, other-lib", invoke(messages));
        assertEquals("", invoke("/app/src/main/res/values/strings.xml:3: error: resource string/z not found."));
        assertEquals("", invoke(null));
    }

    private static String invoke(String messages) throws Exception {
        return (String) Internals.invokeStatic("AndroidAppBuild", "librariesWithUnresolvedReferences",
                new Object[] {messages});
    }

    @Test
    void parseDevices_readsSerialStateAndModel() throws Exception {
        String output = """
                * daemon not running; starting now at tcp:5037
                * daemon started successfully
                List of devices attached
                emulator-5554          device product:sdk_gphone64 model:sdk_gphone64_arm64 device:emu64a
                R58M123ABC             unauthorized usb:1-1 transport_id:2

                """;
        List<?> devices = (List<?>) Internals.invokeStatic("Adb", "parseDevices", output);
        assertEquals(2, devices.size());
        assertEquals("emulator-5554", Internals.invoke(devices.get(0), "serial"));
        assertEquals("device", Internals.invoke(devices.get(0), "state"));
        assertEquals("sdk_gphone64_arm64", Internals.invoke(devices.get(0), "model"));
        assertEquals(true, Internals.invoke(devices.get(0), "isOnline"));
        assertEquals("unauthorized", Internals.invoke(devices.get(1), "state"));
        assertEquals(false, Internals.invoke(devices.get(1), "isOnline"));
        assertEquals(List.of(), Internals.invokeStatic("Adb", "parseDevices", "List of devices attached\n\n"));
    }

    @Test
    void isJavaResource_excludesAsTheAndroidGradlePlugin() throws Exception {
        for (String kept : List.of("META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler",
                "META-INF/androidx.core_core.version", "kotlin/kotlin.kotlin_builtins", "okhttp3/publicsuffixes.gz",
                "META-INF/androidx/graphics/graphics-shapes/LICENSE.txt", "META-INF/README.md", "a/x.kotlin_module")) {
            assertEquals(true, Internals.invokeStatic("AndroidAppBuild", "isJavaResource", kept), kept);
        }
        for (String excluded : List.of("a/B.class", "module-info.class", "META-INF/MANIFEST.MF",
                "META-INF/CERT.SF", "META-INF/CERT.RSA", "META-INF/maven/g/a/pom.xml",
                "META-INF/versions/9/module-info.class", "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/LICENSE.txt", "META-INF/NOTICE", "LICENSE", "kotlin/Any.kotlin_metadata", "a/.hidden",
                ".git/config", "a/.svn/entries", "a/_private/x", "a/thumbs.db", "a/package.html",
                "META-INF/proguard/rules.pro", "META-INF/com.android.tools/r8/rules.pro", "META-INF/x.kotlin_module")) {
            assertEquals(false, Internals.invokeStatic("AndroidAppBuild", "isJavaResource", excluded), excluded);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void javaResourceFilter_appliesTheGivenGlobs() throws Exception {
        Predicate<String> filter = (Predicate<String>) Internals.invokeStatic("AndroidAppBuild",
                "javaResourceFilter", List.of("META-INF/README.md", "/META-INF/CHANGES", "**/*.txt", "a/*.properties"));
        for (String excluded : List.of("META-INF/README.md", "META-INF/CHANGES", "x.txt", "a/b/c.txt",
                "a/x.properties", "META-INF/x.kotlin_module")) {
            assertFalse(filter.test(excluded), excluded);
        }
        // '*' stays in its directory, and a glob without '**' is anchored at the root
        for (String kept : List.of("a/b/x.properties", "b/META-INF/README.md", "META-INF/README.txt.gz",
                "META-INF/services/a.B")) {
            assertTrue(filter.test(kept), kept);
        }
    }

    @Test
    void javaResources_noneForTheKotlinMultiplatformMetadataJars() throws Exception {
        Path metadataJar = tempDir.resolve("kotlinx-coroutines-core.jar");
        Path jvmJar = tempDir.resolve("kotlinx-coroutines-core-jvm.jar");
        writeJar(metadataJar, "META-INF/kotlin-project-structure-metadata.json", "commonMain/default/manifest");
        writeJar(jvmJar, "META-INF/services/a.B", "a/B.class", "META-INF/x.kotlin_module");
        assertEquals(List.of(), javaResourceNames(metadataJar));
        assertEquals(List.of("META-INF/services/a.B"), javaResourceNames(jvmJar));
    }

    @Test
    void extractNativeLibsFalse_fromApi23UnlessAManifestSetsIt() throws Exception {
        Path manifest = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(manifest, "<manifest><application/></manifest>");
        Path explicit = tempDir.resolve("explicit/AndroidManifest.xml");
        Files.createDirectories(explicit.getParent());
        Files.writeString(explicit, "<manifest><application android:extractNativeLibs=\"true\"/></manifest>");
        assertEquals(true, Internals.invokeStatic("AndroidAppBuild", "extractNativeLibsFalse", 23,
                List.of(manifest, tempDir.resolve("missing.xml"))));
        assertEquals(false, Internals.invokeStatic("AndroidAppBuild", "extractNativeLibsFalse", 22, List.of(manifest)));
        assertEquals(false, Internals.invokeStatic("AndroidAppBuild", "extractNativeLibsFalse", 23,
                List.of(manifest, explicit)));
    }

    @SuppressWarnings("unchecked")
    private static List<String> javaResourceNames(Path jar) throws Exception {
        try (ZipFile zipFile = new ZipFile(jar.toFile())) {
            Predicate<String> filter = (Predicate<String>) Internals.invokeStatic("AndroidAppBuild",
                    "javaResourceFilter", List.of());
            List<? extends ZipEntry> entries = (List<? extends ZipEntry>) Internals.invokeStatic("AndroidAppBuild",
                    "javaResources", zipFile, filter);
            return entries.stream().map(ZipEntry::getName).toList();
        }
    }

    private static void writeJar(Path jar, String... names) throws Exception {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                out.write(1);
                out.closeEntry();
            }
        }
    }

    @Test
    void dexNames_followAndroidNaming() throws Exception {
        assertEquals("classes.dex", Internals.invokeStatic("AndroidAppBuild", "dexName", 0));
        assertEquals("classes2.dex", Internals.invokeStatic("AndroidAppBuild", "dexName", 1));
        assertEquals("classes10.dex", Internals.invokeStatic("AndroidAppBuild", "dexName", 9));
        assertEquals(10, Internals.invokeStatic("Dexer", "dexIndex", Path.of("classes10.dex")));
        assertEquals(1, Internals.invokeStatic("Dexer", "dexIndex", Path.of("classes.dex")));
    }

    @Test
    void rClassWriter_withAppValues_writesNonFinalFieldsWithTheAppIds() throws Exception {
        Path appRTxt = tempDir.resolve("app-R.txt");
        Files.writeString(appRTxt, """
                int string app_name 0x7f0e0001
                int string lib_title 0x7f0e0002
                int[] styleable LibView { 0x7f040001, 0x7f040002 }
                int styleable LibView_color 1
                """);
        Path libRTxt = tempDir.resolve("lib-R.txt");
        Files.writeString(libRTxt, """
                int string lib_title 0x0
                int[] styleable LibView { 0x0, 0x0 }
                int styleable LibView_color 1
                """);
        @SuppressWarnings("unchecked")
        Map<String, String> values = (Map<String, String>) Internals.invokeStatic("RClassWriter", "readValues",
                appRTxt);
        Object writer = Internals.invokeStatic("RClassWriter", "withValuesOf", values);
        Internals.invoke(writer, "addSymbols", libRTxt);
        Path classDir = tempDir.resolve("r-classes");
        Internals.invoke(writer, "writeClasses", classDir, "com.example.lib");

        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[] {classDir.toUri().toURL()}, null)) {
            Class<?> strings = loader.loadClass("com.example.lib.R$string");
            assertEquals(0x7f0e0002, strings.getField("lib_title").getInt(null));
            assertThrows(NoSuchFieldException.class, () -> strings.getField("app_name"));
            assertArrayEquals(new int[] {0x7f040001, 0x7f040002},
                    (int[]) loader.loadClass("com.example.lib.R$styleable").getField("LibView").get(null));
        }
    }

    @Test
    void kotlinStdlibAlignment_detectsVersionsBeforeTheMerge() throws Exception {
        assertEquals(true, Internals.invokeStatic("KotlinStdlibAlignment", "isOlderThanMerge",
                JkVersion.of("1.6.21")));
        assertEquals(false, Internals.invokeStatic("KotlinStdlibAlignment", "isOlderThanMerge",
                JkVersion.of("1.8.0")));
        assertEquals(false, Internals.invokeStatic("KotlinStdlibAlignment", "isOlderThanMerge",
                JkVersion.of("2.2.10")));
    }

}
