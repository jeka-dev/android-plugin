package _dev.test;

import dev.jeka.plugins.android.JkAndroidSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CompileSdkTest {

    @TempDir
    Path tempDir;

    @Test
    void getAndroidJar_findsPlatformsNamedWithTheirMinorVersion() throws Exception {
        Path jar37 = Files.createDirectories(tempDir.resolve("platforms/android-37.0")).resolve("android.jar");
        Files.writeString(jar37, "fake");
        Path jar36 = Files.createDirectories(tempDir.resolve("platforms/android-36")).resolve("android.jar");
        Files.writeString(jar36, "fake");
        JkAndroidSdk sdk = JkAndroidSdk.ofLocal(tempDir);
        assertEquals(jar37, sdk.getAndroidJar("37"));
        assertEquals(jar37, sdk.getAndroidJar("37.0"));
        assertEquals(jar36, sdk.getAndroidJar("36"));
        Exception e = assertThrows(IllegalStateException.class, () -> sdk.getAndroidJar("38"));
        assertTrue(e.getMessage().contains("platforms;android-38"), e.getMessage());
    }

    @Test
    void checkCompileSdk_failsWithTheDependenciesNeedingMore() throws Exception {
        Object appcompat = aar("appcompat-1.7.0-0123456789ab", 34);
        Object material = aar("material3-android-1.5.0-0123456789ab", 37);
        Object noMetadata = aar("old-1.0-0123456789ab", -1);
        Internals.invokeStatic("AarArchive", "checkCompileSdk", List.of(appcompat, material, noMetadata), "37.0");
        Exception e = assertThrows(IllegalStateException.class, () -> Internals.invokeStatic("AarArchive",
                "checkCompileSdk", List.of(appcompat, material, noMetadata), "33"));
        assertTrue(e.getMessage().contains("appcompat-1.7.0 needs compileSdk 34"), e.getMessage());
        assertTrue(e.getMessage().contains("material3-android-1.5.0 needs compileSdk 37"), e.getMessage());
        assertTrue(e.getMessage().contains("'@android.compileSdk=37'"), e.getMessage());
        assertFalse(e.getMessage().contains("old-1.0"), e.getMessage());
        assertEquals(36, Internals.invokeStatic("AarArchive", "compileSdkLevel", "android-36.1"));
        assertEquals(0, Internals.invokeStatic("AarArchive", "compileSdkLevel", "Baklava"));
    }

    private Object aar(String dirName, int minCompileSdk) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve(dirName));
        if (minCompileSdk > 0) {
            Path metadata = dir.resolve("META-INF/com/android/build/gradle/aar-metadata.properties");
            Files.createDirectories(metadata.getParent());
            Files.writeString(metadata, "aarFormatVersion=1.0\nminCompileSdk=" + minCompileSdk + "\n");
        }
        Constructor<?> constructor = Class.forName(Internals.PACKAGE + "AarArchive").getDeclaredConstructor(Path.class);
        constructor.setAccessible(true);
        return constructor.newInstance(dir);
    }

}
