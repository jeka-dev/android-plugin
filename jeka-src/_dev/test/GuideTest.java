package _dev.test;

import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuideTest {

    @Test
    void text_givesTheVersionsOfJekaAndOfThePlugin() throws Exception {
        String guide = text("/home/me/.jeka/cache/maven/dev/jeka/android-plugin/0.12.6-1/android-plugin-0.12.6-1.jar");

        assertTrue(guide.contains("jeka.version=0.12.6\n"), guide);
        assertTrue(guide.contains("dev.jeka:android-plugin:0.12.6-1 &"), guide);
        assertFalse(guide.contains("Version}"), guide);
    }

    @Test
    void text_ofThePluginRunFromItsSources_hasNoVersion() throws Exception {
        assertTrue(text("/src/.jeka-work/jeka-src-classes/").contains("dev.jeka:android-plugin:<version> &"));
    }

    @Test
    void text_namesOnlyOptionsAndCommandsOfTheKBean() throws Exception {
        String guide = text("");
        Class<?> kbean = Class.forName(Internals.PACKAGE + "AndroidKBean");

        Matcher options = Pattern.compile("@android\\.(\\w+)").matcher(guide);
        while (options.find()) {
            kbean.getField(options.group(1));  // fails if missing
        }
        Matcher commands = Pattern.compile("jeka (?:project: pack )?android: (\\w+)").matcher(guide);
        int count = 0;
        while (commands.find()) {
            kbean.getMethod(commands.group(1));
            count++;
        }
        assertTrue(count > 5, "No command found in the guide");
    }

    private static String text(String pluginPath) throws Exception {
        return (String) Internals.invokeStatic("Guide", "text", "0.12.6", pluginPath);
    }
}
