package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The guide printed by 'android: guide', shipped in the jar of the plugin.
 */
final class Guide {

    static final String POINTER = "See 'jeka android: guide'.";

    private static final Pattern JAR_NAME = Pattern.compile("android-plugin-(.+)\\.jar");

    private Guide() {
        // Not meant to be instantiated
    }

    /**
     * Returns the guide, with the versions of JeKa and of this plugin in its examples.
     */
    static String text() {
        CodeSource source = Guide.class.getProtectionDomain().getCodeSource();
        return text(JkInfo.getJekaVersion(), source == null ? "" : source.getLocation().getPath());
    }

    static String text(String jekaVersion, String pluginPath) {
        try (InputStream stream = Guide.class.getResourceAsStream("guide.md")) {
            if (stream == null) {
                throw new IllegalStateException("The guide is missing in the plugin. Read "
                        + "https://github.com/jeka-dev/android-plugin instead.");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("${jekaVersion}", jekaVersion)
                    .replace("${pluginVersion}", pluginVersion(pluginPath));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // The version is in the name of the jar. A plugin run from its sources has none.
    private static String pluginVersion(String path) {
        Matcher matcher = JAR_NAME.matcher(path.substring(path.lastIndexOf('/') + 1));
        return matcher.matches() ? matcher.group(1) : "<version>";
    }
}
