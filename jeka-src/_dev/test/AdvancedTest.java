package _dev.test;

import dev.jeka.plugins.android.JkAndroidSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AdvancedTest {

    @TempDir
    Path tempDir;

    @Test
    void featureManifest_isASplitOfTheBaseApp() throws Exception {
        Path source = tempDir.resolve("AndroidManifest.xml");
        Files.writeString(source, """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                    xmlns:dist="http://schemas.android.com/apk/distribution">
                    <dist:module dist:title="@string/title" />
                    <application><activity android:name=".FeatureActivity" /></application>
                </manifest>
                """);
        Class<?> baseClass = Class.forName(Internals.PACKAGE + "FeatureBuild$Base");
        Constructor<?> constructor = baseClass.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object base = constructor.newInstance("com.example.app", 3, "1.2", tempDir.resolve("r.ap_"),
                tempDir.resolve("classes"));
        Path target = tempDir.resolve("out/AndroidManifest.xml");
        Internals.invokeStatic("FeatureBuild", "writeManifest", source, base, "feature", "com.example.feature", 24,
                target);
        String manifest = Files.readString(target);
        assertTrue(manifest.contains("package=\"com.example.app\""), manifest);
        assertTrue(manifest.contains("split=\"feature\""), manifest);
        assertTrue(manifest.contains("android:isFeatureSplit=\"true\""), manifest);
        assertTrue(manifest.contains("android:versionCode=\"3\""), manifest);
        assertTrue(manifest.contains("android:name=\"com.example.feature.FeatureActivity\""), manifest);
        assertTrue(manifest.contains("android:minSdkVersion=\"24\""), manifest);
        assertTrue(manifest.contains("dist:module"), manifest);
    }

    @Test
    void nativeBuild_detectsTheBuildSystem_andChecksTheAbis() throws Exception {
        Constructor<?> constructor = Class.forName(Internals.PACKAGE + "NativeBuild")
                .getDeclaredConstructor(Path.class, Path.class);
        constructor.setAccessible(true);
        Object build = constructor.newInstance(tempDir, tempDir.resolve("out"));
        assertEquals(false, Internals.invoke(build, "hasNativeCode"));
        Files.createDirectories(tempDir.resolve("src/main/cpp"));
        Files.writeString(tempDir.resolve("src/main/cpp/CMakeLists.txt"), "project(x)");
        assertEquals(true, Internals.invoke(build, "hasNativeCode"));

        Class<?> optionsClass = Class.forName(Internals.PACKAGE + "NativeBuild$Options");
        Constructor<?> optionsConstructor = optionsClass.getDeclaredConstructors()[0];
        optionsConstructor.setAccessible(true);
        Object options = optionsConstructor.newInstance(JkAndroidSdk.ofLocal(tempDir), "1", "1",
                List.of("arm64-v8a", "mips"), 24, true, List.of());
        Exception e = assertThrows(IllegalStateException.class, () -> Internals.invoke(build, "build", options));
        assertTrue(e.getMessage().contains("Unknown ABI 'mips'"), e.getMessage());
    }

}
