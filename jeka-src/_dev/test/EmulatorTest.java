package _dev.test;

import dev.jeka.plugins.android.JkAndroidSdk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EmulatorTest {

    @TempDir
    Path tempDir;

    @Test
    void localSdk_givesTheSystemImage_orFailsWithTheSdkmanagerCommand() throws Exception {
        Path image = Files.createDirectories(tempDir.resolve("system-images/android-36/default/arm64-v8a"));
        Files.writeString(image.resolve("system.img"), "fake");
        JkAndroidSdk sdk = JkAndroidSdk.ofLocal(tempDir);
        assertEquals(image, sdk.getSystemImage(36, "default", "arm64-v8a"));
        Exception e = assertThrows(IllegalStateException.class, () -> sdk.getSystemImage(35, "default", "x86_64"));
        assertTrue(e.getMessage().contains("sdkmanager \"system-images;android-35;default;x86_64\""), e.getMessage());
        e = assertThrows(IllegalStateException.class, sdk::getEmulator);
        assertTrue(e.getMessage().contains("sdkmanager \"emulator\""), e.getMessage());
    }

    @Test
    void hostAbi_isOneTheEmulatorRunsNatively() {
        assertTrue(List.of("arm64-v8a", "x86_64").contains(JkAndroidSdk.hostAbi()), JkAndroidSdk.hostAbi());
    }

    @Test
    void avdName_tellsTheImage() throws Exception {
        assertEquals("jeka-api36-google_apis-x86_64",
                Internals.invokeStatic("Emulators", "avdName", 36, "google_apis", "x86_64"));
    }

}
