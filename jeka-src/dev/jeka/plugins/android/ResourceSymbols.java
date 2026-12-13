package dev.jeka.plugins.android;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the symbols of the resources of a library from its resource files, and writes them as an <i>R.txt</i> file,
 * as the Android Gradle plugin does for debug builds (<code>parseLibraryResources</code>), instead of linking them with
 * aapt2.
 * <p>
 * The values are not those of a link: a library compiles against non-final fields, and the app generates the R class
 * of the library again with its own ids. Only the symbols, and the index fields of the styleables, matter.
 */
final class ResourceSymbols {

    // The XML files declaring ids with '@+id/name', in any attribute or text
    private static final Pattern NEW_ID = Pattern.compile("@\\+id/([A-Za-z0-9_.$]+)");

    // Elements of a values file declaring nothing
    private static final Set<String> IGNORED_VALUES = Set.of("public", "public-group", "staging-public-group",
            "staging-public-group-final", "java-symbol", "add-resource", "overlayable", "eat-comment", "skip",
            "feature-flag", "macro");

    // The type of the values elements, by tag
    private static final Map<String, String> VALUE_TYPES = Map.ofEntries(
            Map.entry("string", "string"), Map.entry("color", "color"), Map.entry("dimen", "dimen"),
            Map.entry("bool", "bool"), Map.entry("integer", "integer"), Map.entry("fraction", "fraction"),
            Map.entry("plurals", "plurals"), Map.entry("style", "style"), Map.entry("id", "id"),
            Map.entry("drawable", "drawable"), Map.entry("array", "array"), Map.entry("string-array", "array"),
            Map.entry("integer-array", "array"));

    // type -> resource names, as 'Theme.AppCompat': aapt2 sorts them so, before they become field names
    private final Map<String, Set<String>> symbols = new LinkedHashMap<>();

    // "type name" of the symbols declared in a directory without locale qualifier: as aapt2, the others are left out
    private final Set<String> withDefault = new java.util.HashSet<>();

    // Whether the directory being read has a locale qualifier, as 'values-fr' or 'values-b+sr+Latn'
    private boolean localeDir;

    // styleable name -> attribute names, as 'android:textColor' for an attribute of another package
    private final Map<String, Set<String>> styleables = new LinkedHashMap<>();

    private ResourceSymbols() {
    }

    /**
     * Reads the symbols of the specified resource directories, those of lower priority first.
     */
    static ResourceSymbols read(List<Path> resDirs) {
        ResourceSymbols result = new ResourceSymbols();
        for (Path resDir : resDirs) {
            if (Files.isDirectory(resDir)) {
                result.readResDir(resDir);
            }
        }
        result.removeWithoutDefault();
        return result;
    }

    /**
     * Writes the symbols as <code>aapt2 link --static-lib --merge-only --non-final-ids</code> does: types and names in
     * alphabetical order, values 0, and the attributes of each styleable indexed in alphabetical order, those of other
     * packages (as <code>android:</code>) after the others. The app generating the R classes of the library in this
     * order, the same symbols give the same classes.
     */
    void writeRTxt(Path rTxt) {
        java.util.TreeMap<String, Set<String>> types = new java.util.TreeMap<>();
        symbols.forEach((type, names) -> types.put(type, new java.util.TreeSet<>(names)));
        if (!styleables.isEmpty()) {
            types.putIfAbsent("styleable", new java.util.TreeSet<>());
        }
        List<String> lines = new ArrayList<>();
        Set<String> declaredAttrs = symbols.getOrDefault("attr", Set.of());
        types.forEach((type, names) -> {
            if (type.equals("styleable")) {
                new java.util.TreeMap<>(styleables).forEach((styleable, attrs) -> {
                    List<String> sorted = attrs.stream()
                            .sorted(Comparator.comparing((String attr) -> attr.contains(":"))
                                    .thenComparing(attr -> attr))
                            .toList();
                    String field = fieldName(styleable);
                    lines.add("int[] styleable " + field + " { "
                            + String.join(", ", java.util.Collections.nCopies(sorted.size(), "0x00000000"))
                            + (sorted.isEmpty() ? "}" : " }"));
                    for (int i = 0; i < sorted.size(); i++) {
                        // As aapt2 links the library alone, no index field for an attribute it doesn't declare
                        String attr = sorted.get(i);
                        if (attr.contains(":") || declaredAttrs.contains(attr)) {
                            lines.add("int styleable " + field + "_" + fieldName(attr) + " " + i);
                        }
                    }
                });
                return;
            }
            names.stream().map(ResourceSymbols::fieldName).distinct()
                    .forEach(name -> lines.add("int " + type + " " + name + " 0x00000000"));
        });
        try {
            Files.createDirectories(rTxt.toAbsolutePath().getParent());
            Files.write(rTxt, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void readResDir(Path resDir) {
        try (Stream<Path> dirs = Files.list(resDir)) {
            for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                String dirName = dir.getFileName().toString();
                String type = dirName.contains("-") ? dirName.substring(0, dirName.indexOf('-')) : dirName;
                localeDir = hasLocale(dirName);
                try (Stream<Path> files = Files.list(dir)) {
                    for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                        String fileName = file.getFileName().toString();
                        if (fileName.startsWith(".")) {
                            continue;
                        }
                        if (type.equals("values")) {
                            if (fileName.endsWith(".xml")) {
                                readValues(file);
                            }
                            continue;
                        }
                        int dot = fileName.indexOf('.');
                        add(type, dot < 0 ? fileName : fileName.substring(0, dot));
                        if (!type.equals("raw") && fileName.endsWith(".xml")) {
                            readNewIds(file);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void readNewIds(Path xmlFile) {
        String content;
        try {
            content = Files.readString(xmlFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Matcher matcher = NEW_ID.matcher(content);
        while (matcher.find()) {
            add("id", matcher.group(1));
        }
    }

    private void readValues(Path file) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (InputStream in = Files.newInputStream(file)) {
            XMLStreamReader reader = factory.createXMLStreamReader(in);
            try {
                int depth = 0;
                String currentStyleable = null;
                String currentAttr = null;
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        depth++;
                        String tag = reader.getLocalName();
                        String name = reader.getAttributeValue(null, "name");
                        if (depth == 2) {
                            currentStyleable = null;
                            currentAttr = null;
                            readValue(tag, name, reader.getAttributeValue(null, "type"));
                            if (tag.equals("declare-styleable") && name != null) {
                                currentStyleable = name;
                                styleables.computeIfAbsent(currentStyleable, k -> new LinkedHashSet<>());
                            } else if (tag.equals("attr") && name != null) {
                                currentAttr = name;
                            }
                        } else if (depth == 3 && currentStyleable != null && tag.equals("attr") && name != null) {
                            styleables.get(currentStyleable).add(name);
                            // Without format, a reference to an attribute declared elsewhere, as aapt2 sees it
                            if (!name.contains(":") && reader.getAttributeValue(null, "format") != null) {
                                add("attr", name);
                            }
                            currentAttr = name;
                        } else if ((tag.equals("enum") || tag.equals("flag")) && name != null && currentAttr != null) {
                            add("id", name);
                            if (!currentAttr.contains(":")) {
                                add("attr", currentAttr);
                            }
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        depth--;
                    } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) {
                        Matcher matcher = NEW_ID.matcher(reader.getText());
                        while (matcher.find()) {
                            add("id", matcher.group(1));
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Cannot read the resources of " + file + ": " + e.getMessage(), e);
        }
    }

    private void readValue(String tag, String name, String itemType) {
        if (name == null || IGNORED_VALUES.contains(tag)) {
            return;
        }
        if (tag.equals("item")) {
            if (itemType != null) {
                add(itemType, name);
            }
            return;
        }
        if (tag.equals("attr")) {
            if (!name.contains(":")) {
                add("attr", name);
            }
            return;
        }
        if (tag.equals("declare-styleable")) {
            return;
        }
        String type = VALUE_TYPES.get(tag);
        if (type != null) {
            add(type, name);
        }
    }

    private void add(String type, String name) {
        symbols.computeIfAbsent(type, k -> new LinkedHashSet<>()).add(name);
        if (!localeDir) {
            withDefault.add(type + " " + name);
        }
    }

    // Leaves out the symbols declared only for some locales: aapt2 removes the resources without default value
    private void removeWithoutDefault() {
        symbols.forEach((type, names) -> names.removeIf(name -> !withDefault.contains(type + " " + name)));
        symbols.values().removeIf(Set::isEmpty);
    }

    // The language qualifier: 2 or 3 lower case letters, but the UI modes 'tv' and 'car', or 'b+' (BCP 47)
    static boolean hasLocale(String dirName) {
        String[] qualifiers = dirName.split("-");
        for (int i = 1; i < qualifiers.length; i++) {
            String qualifier = qualifiers[i];
            if (qualifier.startsWith("b+")
                    || (qualifier.matches("[a-z]{2,3}") && !qualifier.equals("tv") && !qualifier.equals("car"))) {
                return true;
            }
        }
        return false;
    }

    // As the fields of the R classes: 'Theme.AppCompat' -> 'Theme_AppCompat', 'android:textColor' -> 'android_textColor'
    static String fieldName(String name) {
        return name.replace('.', '_').replace(':', '_').replace('-', '_');
    }

}
