package dev.jeka.plugins.android;

import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Renders the Compose previews on a device: each top-level function annotated with <code>@Preview</code> is shown
 * by the <code>PreviewActivity</code> of <i>androidx.compose.ui:ui-tooling</i>, then captured.
 */
final class Previews {

    static final String PREVIEW_ACTIVITY = "androidx.compose.ui.tooling.PreviewActivity";

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)", Pattern.MULTILINE);

    private static final Pattern JVM_NAME = Pattern.compile("@file:JvmName\\(\\s*\"([\\w$]+)\"\\s*\\)");

    private static final Pattern PREVIEW = Pattern.compile("@Preview\\b(?!Parameter)");

    private static final Pattern FUN = Pattern.compile("\\bfun\\s+(\\w+)\\s*\\(");

    private Previews() {
    }

    /**
     * A preview function.
     *
     * @param className Class holding the function, as <i>com.example.MainActivityKt</i>.
     */
    record Preview(String className, String function, Path source) {

        String composable() {
            return className + "." + function;
        }
    }

    /**
     * Returns the top-level functions annotated with @Preview in the Kotlin sources of the specified directory.
     */
    static List<Preview> find(Path sourceDir) {
        List<Preview> result = new ArrayList<>();
        if (!Files.isDirectory(sourceDir)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(sourceDir)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".kt")).sorted().toList()) {
                result.addAll(find(Files.readString(file), file));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result;
    }

    static List<Preview> find(String source, Path file) {
        List<Preview> result = new ArrayList<>();
        String code = withoutComments(source);
        Matcher packageMatcher = PACKAGE.matcher(code);
        String packageName = packageMatcher.find() ? packageMatcher.group(1) + "." : "";
        Matcher jvmName = JVM_NAME.matcher(code);
        String fileName = file.getFileName().toString().replaceFirst("\\.kt$", "");
        String className = packageName + (jvmName.find() ? jvmName.group(1)
                : Character.toUpperCase(fileName.charAt(0)) + fileName.substring(1) + "Kt");
        Matcher preview = PREVIEW.matcher(code);
        while (preview.find()) {
            Matcher function = FUN.matcher(code);
            if (function.find(preview.end()) && depth(code, preview.start()) == 0) {
                Preview found = new Preview(className, function.group(1), file);
                if (!result.contains(found)) {
                    result.add(found);
                }
            }
        }
        return result;
    }

    // Brace depth at the specified position: 0 for top-level declarations
    private static int depth(String code, int position) {
        int depth = 0;
        for (int i = 0; i < position; i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
        }
        return depth;
    }

    private static String withoutComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    /**
     * Writes an HTML page showing the captured previews, and returns its path.
     */
    static Path writeIndex(Path dir, List<Preview> previews) {
        StringBuilder sb = new StringBuilder("<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\">"
                + "<title>Compose previews</title><style>body{font-family:sans-serif;margin:16px}"
                + "figure{display:inline-block;margin:8px;vertical-align:top}"
                + "img{max-width:270px;border:1px solid #ccc}</style></head><body>\n<h1>Compose previews</h1>\n");
        for (Preview preview : previews) {
            sb.append("<figure><img src=\"").append(fileName(preview)).append("\" alt=\"").append(preview.function())
                    .append("\"><figcaption>").append(preview.composable()).append("</figcaption></figure>\n");
        }
        sb.append("</body></html>\n");
        Path index = dir.resolve("index.html");
        JkUtilsPath.createDirectories(dir);
        try {
            Files.writeString(index, sb.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return index;
    }

    static String fileName(Preview preview) {
        return preview.composable().replace('$', '_') + ".png";
    }

}
