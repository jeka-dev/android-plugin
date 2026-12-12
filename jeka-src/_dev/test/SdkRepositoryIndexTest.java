package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SdkRepositoryIndexTest {

    // Excerpt of https://dl.google.com/android/repository/repository2-3.xml
    private static final String INDEX = """
            <?xml version="1.0" ?>
            <sdk:sdk-repository xmlns:sdk="http://schemas.android.com/sdk/android/repo/repository2/03"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <channel id="channel-0">stable</channel>
              <channel id="channel-1">beta</channel>
              <remotePackage path="platforms;android-36">
                <revision><major>3</major></revision>
                <channelRef ref="channel-1"/>
                <archives><archive><complete>
                  <size>70</size><checksum type="sha1">beta</checksum><url>platform-36_r03.zip</url>
                </complete></archive></archives>
              </remotePackage>
              <remotePackage path="platforms;android-36">
                <revision><major>2</major></revision>
                <channelRef ref="channel-0"/>
                <archives><archive><complete>
                  <size>65878410</size><checksum type="sha1">2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576</checksum>
                  <url>platform-36_r02.zip</url>
                </complete></archive></archives>
              </remotePackage>
              <remotePackage path="platforms;android-36.1">
                <revision><major>1</major></revision>
                <channelRef ref="channel-0"/>
                <archives><archive><complete>
                  <size>1</size><checksum type="sha1">other</checksum><url>platform-36.1_r01.zip</url>
                </complete></archive></archives>
              </remotePackage>
            </sdk:sdk-repository>
            """;

    @TempDir
    Path tempDir;

    @Test
    void findArchive_prefersTheStableChannel() throws Exception {
        Object archive = findArchive("platforms;android-36");
        assertEquals("platform-36_r02.zip", accessor(archive, "url"));
        assertEquals("2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576", accessor(archive, "sha1"));
        assertEquals(65878410L, accessor(archive, "size"));
    }

    @Test
    void findArchive_matchesTheExactPath() throws Exception {
        assertEquals("platform-36.1_r01.zip", accessor(findArchive("platforms;android-36.1"), "url"));
    }

    @Test
    void findArchive_unknownPackage_failsWithAHint() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> findArchive("platforms;android-99"));
        assertTrue(e.getMessage().contains("@android.compileSdk"), e.getMessage());
    }

    private Object findArchive(String packagePath) throws Exception {
        Path index = tempDir.resolve("repository2-3.xml");
        Files.writeString(index, INDEX);
        return Internals.invokeStatic("JkAndroidSdk", "findArchive", index, packagePath);
    }

    private static Object accessor(Object record, String name) throws Exception {
        Method method = record.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(record);
    }

}
