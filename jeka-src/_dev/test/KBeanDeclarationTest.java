package _dev.test;

import dev.jeka.core.tool.KBean;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * From JeKa 0.11.77, a KBean in a jar is found only if the jar lists it in 'META-INF/jeka-kbeans'.
 */
class KBeanDeclarationTest {

    private static final String KBEAN_CLASS = "dev.jeka.plugins.android.AndroidKBean";

    @Test
    void jekaKbeans_declaresThePluginKBean() throws Exception {
        List<String> declared = declaredKBeans();

        assertTrue(declared.contains(KBEAN_CLASS), "META-INF/jeka-kbeans doesn't declare " + KBEAN_CLASS
                + ". Declared: " + declared);
        for (String className : declared) {
            if (className.startsWith("dev.jeka.plugins.android.")) {
                Class<?> clazz = Class.forName(className);
                assertTrue(KBean.class.isAssignableFrom(clazz), className + " is not a KBean");
            }
        }
    }

    private static List<String> declaredKBeans() throws Exception {
        List<String> result = new ArrayList<>();
        ClassLoader classLoader = KBeanDeclarationTest.class.getClassLoader();
        for (URL url : Collections.list(classLoader.getResources("META-INF/jeka-kbeans"))) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                reader.lines().map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .forEach(result::add);
            }
        }
        return result;
    }

}
