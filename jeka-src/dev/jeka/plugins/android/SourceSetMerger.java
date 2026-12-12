package dev.jeka.plugins.android;

import dev.jeka.core.api.file.JkPathTree;
import dev.jeka.core.api.utils.JkUtilsPath;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Merges the source sets of a library variant (main, build type, flavors) into one, as the Android Gradle plugin
 * does: what a source set of higher priority declares replaces what a source set of lower priority declares.
 * <ul>
 *     <li>Resources: by resource, not by file. A <i>values</i> resource replaces the one of the same type and name,
 *     whatever its file; another resource replaces the one of the same folder and name, whatever its extension.</li>
 *     <li>Assets: by path.</li>
 *     <li>Manifests: the elements of the overlays replace those of the same tag and <code>android:name</code>,
 *     at the top level and in <code>&lt;application&gt;</code>; the others are added.</li>
 * </ul>
 */
final class SourceSetMerger {

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    private SourceSetMerger() {
    }

    /**
     * Merges the specified resource folders, the lowest priority first, into the target folder.
     */
    static void mergeResources(List<Path> resDirs, Path target) {
        JkPathTree.of(target).createIfNotExist().deleteContent();
        // folder/name -> file, for the resources other than values
        Map<String, Path> files = new LinkedHashMap<>();
        // values folder -> file name -> documents, in priority order
        Map<String, Map<String, Document>> values = new LinkedHashMap<>();
        // values folder -> resource key -> element
        Map<String, Map<String, Element>> valueElements = new LinkedHashMap<>();
        for (Path resDir : resDirs) {
            for (Path folder : list(resDir)) {
                if (!Files.isDirectory(folder)) {
                    continue;
                }
                String folderName = folder.getFileName().toString();
                for (Path file : list(folder)) {
                    String fileName = file.getFileName().toString();
                    if (folderName.equals("values") || folderName.startsWith("values-")) {
                        Document document = parse(file);
                        Map<String, Element> elements = valueElements.computeIfAbsent(folderName,
                                k -> new LinkedHashMap<>());
                        for (Element element : childElements(document.getDocumentElement())) {
                            String key = valueKey(element);
                            Element replaced = key == null ? null : elements.put(key, element);
                            if (replaced != null) {
                                replaced.getParentNode().removeChild(replaced);
                            }
                        }
                        Map<String, Document> documents = values.computeIfAbsent(folderName,
                                k -> new LinkedHashMap<>());
                        // Same file name in several source sets: both kept, under distinct names
                        String name = documents.containsKey(fileName)
                                ? resDir.getParent().getFileName() + "_" + fileName : fileName;
                        documents.put(name, document);
                    } else {
                        files.put(folderName + "/" + resourceName(fileName), file);
                    }
                }
            }
        }
        files.forEach((key, file) -> {
            Path copy = target.resolve(key.substring(0, key.indexOf('/'))).resolve(file.getFileName().toString());
            JkUtilsPath.createDirectories(copy.getParent());
            JkUtilsPath.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        });
        values.forEach((folder, documents) -> documents.forEach((name, document) -> {
            if (!childElements(document.getDocumentElement()).isEmpty()) {
                write(document, target.resolve(folder).resolve(name));
            }
        }));
    }

    /**
     * Copies the specified asset folders, the lowest priority first, into the target folder.
     */
    static void mergeAssets(List<Path> assetDirs, Path target) {
        JkPathTree.of(target).createIfNotExist().deleteContent();
        for (Path dir : assetDirs) {
            if (Files.isDirectory(dir)) {
                JkPathTree.of(dir).copyTo(target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Merges the specified overlay manifests, the lowest priority first, into the target manifest.
     */
    static void mergeManifests(Path target, List<Path> overlays) {
        Document document = parse(target);
        Element manifest = document.getDocumentElement();
        for (Path overlay : overlays) {
            Element overlayManifest = parse(overlay).getDocumentElement();
            for (Element element : childElements(overlayManifest)) {
                if (element.getTagName().equals("uses-sdk")) {
                    continue;  // given by @android.minSdk
                }
                if (element.getTagName().equals("application")) {
                    Element application = firstChild(manifest, "application");
                    if (application == null) {
                        manifest.appendChild(document.importNode(element, true));
                        continue;
                    }
                    for (int i = 0; i < element.getAttributes().getLength(); i++) {
                        Node attribute = element.getAttributes().item(i);
                        application.setAttributeNode((org.w3c.dom.Attr) document.importNode(attribute, true));
                    }
                    for (Element child : childElements(element)) {
                        replaceOrAppend(application, document.importNode(child, true));
                    }
                } else {
                    replaceOrAppend(manifest, document.importNode(element, true));
                }
            }
        }
        write(document, target);
    }

    // Replaces the child of the same tag and android:name, or appends
    private static void replaceOrAppend(Element parent, Node imported) {
        Element element = (Element) imported;
        String name = element.getAttributeNS(ANDROID_NS, "name");
        if (!name.isEmpty()) {
            for (Element existing : childElements(parent)) {
                if (existing.getTagName().equals(element.getTagName())
                        && name.equals(existing.getAttributeNS(ANDROID_NS, "name"))) {
                    parent.replaceChild(element, existing);
                    return;
                }
            }
        }
        parent.appendChild(element);
    }

    // The type and name of a values resource, as 'string/app_name', or null if it has no name
    static String valueKey(Element element) {
        String name = element.getAttribute("name");
        if (name.isEmpty()) {
            return null;
        }
        String tag = element.getTagName();
        String type = switch (tag) {
            case "item" -> element.getAttribute("type").isEmpty() ? "item" : element.getAttribute("type");
            case "string-array", "integer-array" -> "array";
            case "declare-styleable" -> "styleable";
            default -> tag;
        };
        return type + "/" + name;
    }

    // The name of a resource file, without its extensions, as 'icon' for icon.9.png
    static String resourceName(String fileName) {
        int dot = fileName.indexOf('.');
        return dot < 0 ? fileName : fileName.substring(0, dot);
    }

    private static List<Path> list(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Element> childElements(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                result.add(element);
            }
        }
        return result;
    }

    private static Element firstChild(Element parent, String tag) {
        return childElements(parent).stream().filter(element -> element.getTagName().equals(tag)).findFirst()
                .orElse(null);
    }

    private static Document parse(Path file) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(file.toFile());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    private static void write(Document document, Path target) {
        try {
            JkUtilsPath.createDirectories(target.getParent());
            var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "utf-8");
            transformer.transform(new DOMSource(document), new StreamResult(target.toFile()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot write " + target + ": " + e.getMessage(), e);
        }
    }

}
