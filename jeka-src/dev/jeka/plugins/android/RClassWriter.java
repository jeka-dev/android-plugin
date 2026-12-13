package dev.jeka.plugins.android;

import dev.jeka.core.api.utils.JkUtilsPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the class files of an <code>R</code> class from symbol files (<i>R.txt</i>), with non-final fields.
 * <p>
 * In a library, their values don't matter: these classes are used to compile against, and are not packaged. In an
 * app, they take the values of the app's symbols, and are not final so that R8 sees the resources used by the code.
 */
final class RClassWriter {

    // resource type -> field name -> field
    private final Map<String, Map<String, RClassBytecode.Field>> fields = new LinkedHashMap<>();

    // "<type> <name>" -> value, replacing the values of the added symbols
    private final Map<String, String> values;

    RClassWriter() {
        this(Map.of());
    }

    private RClassWriter(Map<String, String> values) {
        this.values = values;
    }

    /**
     * Returns a writer whose values are the ones of the specified symbols.
     */
    static RClassWriter withValuesOf(Map<String, String> values) {
        return new RClassWriter(values);
    }

    /**
     * Reads the values of the specified symbol file, keyed by "&lt;type&gt; &lt;name&gt;".
     */
    static Map<String, String> readValues(Path rTxt) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : readLines(rTxt)) {
            String[] parts = line.trim().split(" ", 4);
            if (parts.length == 4) {
                result.putIfAbsent(parts[1] + " " + parts[2], parts[3].trim());
            }
        }
        return result;
    }

    void addSymbols(Path rTxt) {
        for (String line : readLines(rTxt)) {
            addSymbol(line.trim());
        }
    }

    private static List<String> readLines(Path rTxt) {
        try {
            return Files.readAllLines(rTxt);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Line format: 'int <type> <name> <value>' or 'int[] styleable <name> { <values> }'
    void addSymbol(String line) {
        if (line.isEmpty()) {
            return;
        }
        String[] parts = line.split(" ", 4);
        if (parts.length < 4) {
            throw new IllegalArgumentException("Malformed R.txt line: " + line);
        }
        String javaType = parts[0];
        String resType = parts[1];
        String name = parts[2];
        String value = values.getOrDefault(resType + " " + name, parts[3].trim());
        RClassBytecode.Field field;
        try {
            field = "int[]".equals(javaType) ? new RClassBytecode.Field(name, 0, parseArray(value))
                    : new RClassBytecode.Field(name, parseInt(value), null);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Malformed R.txt line: " + line, e);
        }
        fields.computeIfAbsent(resType, k -> new LinkedHashMap<>()).putIfAbsent(name, field);
    }

    // As '0x7f010001' or '3'; ids above 0x7fffffff, as those of the feature packages, are negative ints
    private static int parseInt(String value) {
        String text = value.trim();
        if (text.startsWith("0x") || text.startsWith("0X")) {
            return (int) Long.parseLong(text.substring(2), 16);
        }
        return (int) Long.parseLong(text);
    }

    // As '{ 0x7f010000, 0x01010098 }'
    private static int[] parseArray(String value) {
        String text = value.trim();
        if (!text.startsWith("{") || !text.endsWith("}")) {
            throw new NumberFormatException(value);
        }
        String content = text.substring(1, text.length() - 1).trim();
        if (content.isEmpty()) {
            return new int[0];
        }
        return Arrays.stream(content.split(",")).mapToInt(RClassWriter::parseInt).toArray();
    }

    boolean isEmpty() {
        return fields.isEmpty();
    }

    /**
     * Returns the class files of the R class of the specified package, keyed by their path, as
     * <i>com/example/R$string.class</i>.
     */
    Map<String, byte[]> classFiles(String packageName) {
        Map<String, List<RClassBytecode.Field>> fieldsByType = new LinkedHashMap<>();
        fields.forEach((type, typeFields) -> fieldsByType.put(type, new ArrayList<>(typeFields.values())));
        return RClassBytecode.classFiles(packageName, fieldsByType);
    }

    /**
     * Writes the class files of all the specified R classes in a jar, keyed by their path. The jar is left as is
     * when its content is unchanged: compilations see the same file. Read only by the build, it is not compressed.
     */
    static void writeJar(Path jar, Map<String, byte[]> classFiles) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = Zips.open(bytes, true)) {
            for (Map.Entry<String, byte[]> entry : classFiles.entrySet()) {
                Zips.putBytes(zip, entry.getKey(), entry.getValue(), false);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        writeIfChanged(jar, bytes.toByteArray());
    }

    /**
     * Writes the class files of the R class of the specified package under the specified class directory, keeping
     * the files whose content is unchanged. Returns the R class file.
     */
    Path writeClasses(Path classDir, String packageName) {
        Path result = null;
        for (Map.Entry<String, byte[]> entry : classFiles(packageName).entrySet()) {
            Path file = classDir.resolve(entry.getKey());
            result = result == null ? file : result;
            writeIfChanged(file, entry.getValue());
        }
        return result;
    }

    private static void writeIfChanged(Path file, byte[] content) {
        try {
            if (Files.isRegularFile(file) && Arrays.equals(Files.readAllBytes(file), content)) {
                return;
            }
            JkUtilsPath.createDirectories(file.getParent());
            Files.write(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
