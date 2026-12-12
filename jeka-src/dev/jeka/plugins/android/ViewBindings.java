package dev.jeka.plugins.android;

import dev.jeka.core.api.utils.JkUtilsPath;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Generates the View Binding classes: for each layout, a <code>&lt;Layout&gt;Binding</code> class in the
 * <code>databinding</code> sub-package of the namespace, with a field for each view having an id, as the Android
 * Gradle plugin does.
 */
final class ViewBindings {

    static final String VIEWBINDING_MODULE = "androidx.databinding:viewbinding";

    static final String DEFAULT_VERSION = "9.5.3";

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    private static final String TOOLS_NS = "http://schemas.android.com/tools";

    private static final Set<String> ANDROID_VIEW_PACKAGE = Set.of("View", "ViewGroup", "ViewStub", "SurfaceView",
            "TextureView");

    // Not views. FragmentContainerView is one, bound as by the Android Gradle plugin.
    private static final Set<String> SKIPPED_TAGS = Set.of("requestFocus", "tag", "fragment");

    private ViewBindings() {
    }

    /**
     * A view having an id in a layout.
     *
     * @param type          Class of the field: a view class, or the binding class of an included layout.
     * @param includeLayout Name of the included layout, or null.
     * @param root          Whether it is the root view of the layout: bound to the root view, whatever its id, as an
     *                      &lt;include&gt; with an id replaces it.
     */
    record BoundView(String id, String type, String includeLayout, boolean root) {
    }

    record Layout(String name, String rootType, boolean merge, Map<String, BoundView> views,
                  Set<String> optionalIds) {
    }

    /**
     * Generates the binding classes of the layouts of the specified resource directory.
     */
    static int generate(Path resDir, String namespace, Path sourceDir) {
        Map<String, Layout> layouts = readLayouts(resDir);
        layouts.values().forEach(layout -> write(layout, namespace, sourceDir));
        return layouts.size();
    }

    // The layouts by name, merging their configurations (layout-land...): an id missing from some is optional
    static Map<String, Layout> readLayouts(Path resDir) {
        Map<String, List<Layout>> variants = new TreeMap<>();
        if (!Files.isDirectory(resDir)) {
            return Map.of();
        }
        try (Stream<Path> dirs = Files.list(resDir)) {
            for (Path dir : dirs.filter(Files::isDirectory)
                    .filter(dir -> dir.getFileName().toString().equals("layout")
                            || dir.getFileName().toString().startsWith("layout-"))
                    .sorted().toList()) {
                try (Stream<Path> files = Files.list(dir)) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".xml")).sorted().toList()) {
                        Layout layout = parse(file);
                        if (layout != null) {
                            variants.computeIfAbsent(layout.name(), k -> new ArrayList<>()).add(layout);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Layout> result = new TreeMap<>();
        variants.forEach((name, list) -> result.put(name, merge(list)));
        return result;
    }

    private static Layout merge(List<Layout> variants) {
        Layout first = variants.get(0);
        if (variants.size() == 1) {
            return first;
        }
        Map<String, BoundView> views = new LinkedHashMap<>();
        Set<String> optional = new TreeSet<>();
        for (Layout variant : variants) {
            variant.views().forEach((id, view) -> {
                BoundView existing = views.get(id);
                if (existing == null) {
                    views.put(id, view);
                } else if (!existing.type().equals(view.type())) {
                    views.put(id, new BoundView(id, "android.view.View", null, false));
                } else if (existing.root() != view.root()) {
                    views.put(id, new BoundView(id, existing.type(), existing.includeLayout(), false));
                }
            });
        }
        for (String id : views.keySet()) {
            if (variants.stream().anyMatch(variant -> !variant.views().containsKey(id))) {
                optional.add(id);
            }
        }
        boolean sameRoot = variants.stream().allMatch(variant -> variant.rootType().equals(first.rootType()));
        return new Layout(first.name(), sameRoot ? first.rootType() : "android.view.View", first.merge(), views,
                optional);
    }

    // Returns null if the layout is ignored (tools:viewBindingIgnore)
    static Layout parse(Path file) {
        Element root;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            root = factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot parse layout " + file + ": " + e.getMessage(), e);
        }
        if ("true".equals(root.getAttributeNS(TOOLS_NS, "viewBindingIgnore"))) {
            return null;
        }
        if (root.getTagName().equals("layout")) {
            return null;  // a data binding layout
        }
        String name = file.getFileName().toString().replaceFirst("\\.xml$", "");
        boolean merge = root.getTagName().equals("merge");
        Map<String, BoundView> views = new LinkedHashMap<>();
        collect(root, views);
        return new Layout(name, merge ? "android.view.View" : viewClass(root), merge, views, Set.of());
    }

    private static void collect(Element element, Map<String, BoundView> views) {
        String tag = element.getTagName();
        if (!SKIPPED_TAGS.contains(tag)) {
            String id = idName(element.getAttributeNS(ANDROID_NS, "id"));
            if (id != null) {
                if (tag.equals("include")) {
                    String layout = element.getAttribute("layout").replaceFirst("^@layout/", "");
                    views.putIfAbsent(id, new BoundView(id, bindingClassName(layout), layout, false));
                } else if (!tag.equals("merge")) {
                    views.putIfAbsent(id, new BoundView(id, viewClass(element), null,
                            element.getParentNode() instanceof org.w3c.dom.Document));
                }
            }
        }
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element childElement) {
                collect(childElement, views);
            }
        }
    }

    private static String idName(String id) {
        if (id.startsWith("@+id/")) {
            return id.substring(5);
        }
        if (id.startsWith("@id/")) {
            return id.substring(4);
        }
        // An id of the platform, as @android:id/content: bound too, as by the Android Gradle plugin
        if (id.startsWith("@android:id/")) {
            return FRAMEWORK_ID_PREFIX + id.substring(12);
        }
        return null;
    }

    private static final String FRAMEWORK_ID_PREFIX = "android:";

    // The R field of the id, as R.id.title or android.R.id.content
    static String rField(String id) {
        return id.startsWith(FRAMEWORK_ID_PREFIX) ? "android.R.id." + id.substring(FRAMEWORK_ID_PREFIX.length())
                : "R.id." + id;
    }

    static String viewClass(Element element) {
        String tag = element.getTagName();
        if (tag.equals("view")) {
            String className = element.getAttribute("class");
            return className.isEmpty() ? "android.view.View" : className;
        }
        if (tag.contains(".")) {
            return tag;
        }
        if (ANDROID_VIEW_PACKAGE.contains(tag)) {
            return "android.view." + tag;
        }
        if (tag.equals("WebView")) {
            return "android.webkit.WebView";
        }
        return "android.widget." + tag;
    }

    static String bindingClassName(String layoutName) {
        return camelCase(layoutName, true) + "Binding";
    }

    static String fieldName(String id) {
        String name = id.startsWith(FRAMEWORK_ID_PREFIX) ? id.substring(FRAMEWORK_ID_PREFIX.length()) : id;
        return camelCase(name, false);
    }

    private static String camelCase(String name, boolean capitalizeFirst) {
        StringBuilder sb = new StringBuilder();
        boolean upper = capitalizeFirst;
        for (char c : name.toCharArray()) {
            if (c == '_' || c == '.' || c == '-') {
                upper = sb.length() > 0 || capitalizeFirst;
                continue;
            }
            sb.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        return sb.toString();
    }

    static String source(Layout layout, String namespace) {
        String className = bindingClassName(layout.name());
        String rootType = layout.rootType();
        StringBuilder sb = new StringBuilder();
        sb.append("/* Generated by the JeKa Android plugin. Do not modify. */\n");
        sb.append("package ").append(namespace).append(".databinding;\n\n");
        sb.append("import ").append(namespace).append(".R;\n\n");
        sb.append("public final class ").append(className).append(" implements androidx.viewbinding.ViewBinding {\n\n");
        sb.append("    private final ").append(rootType).append(" rootView;\n\n");
        for (BoundView view : layout.views().values()) {
            if (layout.optionalIds().contains(view.id())) {
                sb.append("    /** Present in some configurations of the layout only: may be null. */\n");
            }
            sb.append("    public final ").append(view.type()).append(' ').append(fieldName(view.id())).append(";\n\n");
        }
        // Constructor
        sb.append("    private ").append(className).append('(').append(rootType).append(" rootView");
        layout.views().values().forEach(view -> sb.append(", ").append(view.type()).append(' ')
                .append(fieldName(view.id())));
        sb.append(") {\n        this.rootView = rootView;\n");
        layout.views().values().forEach(view -> sb.append("        this.").append(fieldName(view.id()))
                .append(" = ").append(fieldName(view.id())).append(";\n"));
        sb.append("    }\n\n");
        sb.append("    @Override\n    public ").append(rootType).append(" getRoot() {\n        return rootView;\n    }\n\n");
        // Inflate
        if (layout.merge()) {
            sb.append("    public static ").append(className).append(" inflate(android.view.LayoutInflater inflater, ")
                    .append("android.view.ViewGroup parent) {\n")
                    .append("        if (parent == null) {\n")
                    .append("            throw new NullPointerException(\"parent\");\n        }\n")
                    .append("        inflater.inflate(R.layout.").append(layout.name()).append(", parent);\n")
                    .append("        return bind(parent);\n    }\n\n");
        } else {
            sb.append("    public static ").append(className).append(" inflate(android.view.LayoutInflater inflater) {\n")
                    .append("        return inflate(inflater, null, false);\n    }\n\n");
            sb.append("    public static ").append(className).append(" inflate(android.view.LayoutInflater inflater, ")
                    .append("android.view.ViewGroup parent, boolean attachToParent) {\n")
                    .append("        android.view.View root = inflater.inflate(R.layout.").append(layout.name())
                    .append(", parent, false);\n")
                    .append("        if (attachToParent) {\n            parent.addView(root);\n        }\n")
                    .append("        return bind(root);\n    }\n\n");
        }
        // Bind
        sb.append("    public static ").append(className).append(" bind(android.view.View rootView) {\n");
        for (BoundView view : layout.views().values()) {
            String field = fieldName(view.id());
            boolean optional = layout.optionalIds().contains(view.id());
            if (view.root() && !optional) {
                // The root view, whose id an <include> may replace
                sb.append("        ").append(view.type()).append(' ').append(field).append(" = (")
                        .append(view.type()).append(") rootView;\n");
                continue;
            }
            if (view.includeLayout() == null) {
                sb.append("        ").append(view.type()).append(' ').append(field)
                        .append(" = rootView.findViewById(").append(rField(view.id())).append(");\n");
            } else {
                sb.append("        android.view.View ").append(field).append("View = rootView.findViewById(")
                        .append(rField(view.id())).append(");\n");
            }
            if (!optional) {
                String checked = view.includeLayout() == null ? field : field + "View";
                sb.append("        if (").append(checked).append(" == null) {\n")
                        .append("            throw new NullPointerException(\"Missing required view with ID: \" + ")
                        .append("rootView.getResources().getResourceName(").append(rField(view.id())).append("));\n")
                        .append("        }\n");
            }
            if (view.includeLayout() != null) {
                sb.append("        ").append(view.type()).append(' ').append(field).append(" = ")
                        .append(optional ? field + "View == null ? null : " : "")
                        .append(view.type()).append(".bind(").append(field).append("View);\n");
            }
        }
        sb.append("        return new ").append(className).append("((").append(rootType).append(") rootView");
        layout.views().values().forEach(view -> sb.append(", ").append(fieldName(view.id())));
        sb.append(");\n    }\n\n}\n");
        return sb.toString();
    }

    private static void write(Layout layout, String namespace, Path sourceDir) {
        Path file = sourceDir.resolve(namespace.replace('.', '/')).resolve("databinding")
                .resolve(bindingClassName(layout.name()) + ".java");
        JkUtilsPath.createDirectories(file.getParent());
        try {
            Files.writeString(file, source(layout, namespace));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
