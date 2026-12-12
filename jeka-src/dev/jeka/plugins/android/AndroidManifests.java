package dev.jeka.plugins.android;

import dev.jeka.core.api.system.JkLog;
import dev.jeka.core.api.utils.JkUtilsPath;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Reads and processes Android manifests.
 */
final class AndroidManifests {

    static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    private AndroidManifests() {
    }

    /**
     * Returns the <code>package</code> attribute of the specified manifest, or <code>null</code> if the file or
     * the attribute is missing.
     */
    static String packageOf(Path manifest) {
        if (!Files.isRegularFile(manifest)) {
            return null;
        }
        String result = parse(manifest).getDocumentElement().getAttribute("package");
        return result.isBlank() ? null : result.trim();
    }

    /**
     * Writes the manifest of a library: the source manifest, if any, with the <code>package</code> set to the
     * namespace and a <code>uses-sdk</code> element holding the min SDK.
     */
    static void processLibraryManifest(Path source, String namespace, int minSdk, Path target) {
        Document document;
        if (Files.isRegularFile(source)) {
            document = parse(source);
        } else {
            document = newDocumentBuilder().newDocument();
            Element manifest = document.createElement("manifest");
            manifest.setAttributeNS("http://www.w3.org/2000/xmlns/", "xmlns:android", ANDROID_NS);
            document.appendChild(manifest);
        }
        Element manifest = document.getDocumentElement();
        String sourcePackage = manifest.getAttribute("package");
        if (!sourcePackage.isBlank() && !sourcePackage.equals(namespace)) {
            JkLog.warn("The package '%s' of %s is ignored: the namespace '%s' is used. Remove the package "
                    + "attribute from the manifest.", sourcePackage, source, namespace);
        }
        manifest.setAttribute("package", namespace);

        NodeList usesSdks = manifest.getElementsByTagName("uses-sdk");
        for (int i = usesSdks.getLength() - 1; i >= 0; i--) {
            Element usesSdk = (Element) usesSdks.item(i);
            if (usesSdk.hasAttributeNS(ANDROID_NS, "minSdkVersion")) {
                JkLog.warn("The minSdkVersion of %s is ignored: @android.minSdk=%s is used.", source, minSdk);
            }
            usesSdk.getParentNode().removeChild(usesSdk);
        }
        Element usesSdk = document.createElement("uses-sdk");
        usesSdk.setAttributeNS(ANDROID_NS, "android:minSdkVersion", Integer.toString(minSdk));
        Node first = firstElement(manifest);
        manifest.insertBefore(usesSdk, first);
        write(document, target);
    }

    private static final Set<String> COMPONENT_TAGS = Set.of("application", "activity", "activity-alias",
            "service", "receiver", "provider", "instrumentation");

    private static final List<String> CLASS_ATTRIBUTES = List.of("name", "targetActivity", "backupAgent",
            "manageSpaceActivity", "parentActivityName");

    /**
     * Writes the main manifest of an application, to be merged: the source manifest with the <code>package</code>
     * set to the namespace, relative class names (<code>.MainActivity</code>) made absolute, and no
     * <code>uses-sdk</code>, given to the merger instead.
     */
    static void processAppManifest(Path source, String namespace, Path target) {
        if (!Files.isRegularFile(source)) {
            throw new IllegalStateException("No Android manifest found at " + source + ". An application needs "
                    + "one, declaring at least its activities.");
        }
        Document document = parse(source);
        Element manifest = document.getDocumentElement();
        String sourcePackage = manifest.getAttribute("package");
        if (!sourcePackage.isBlank() && !sourcePackage.equals(namespace)) {
            JkLog.warn("The package '%s' of %s is ignored: the namespace '%s' is used. Remove the package "
                    + "attribute from the manifest.", sourcePackage, source, namespace);
        }
        manifest.setAttribute("package", namespace);
        NodeList usesSdks = manifest.getElementsByTagName("uses-sdk");
        for (int i = usesSdks.getLength() - 1; i >= 0; i--) {
            Element usesSdk = (Element) usesSdks.item(i);
            if (usesSdk.hasAttributeNS(ANDROID_NS, "minSdkVersion")
                    || usesSdk.hasAttributeNS(ANDROID_NS, "targetSdkVersion")) {
                JkLog.warn("The uses-sdk element of %s is ignored: @android.minSdk and @android.targetSdk are used.",
                        source);
            }
            usesSdk.getParentNode().removeChild(usesSdk);
        }
        expandClassNames(manifest, namespace);
        write(document, target);
    }

    /**
     * Writes a manifest of a source set other than main, to be merged as an overlay: relative class names are made
     * absolute, the package and the uses-sdk are removed.
     */
    static void processOverlayManifest(Path source, String namespace, Path target) {
        Document document = parse(source);
        Element manifest = document.getDocumentElement();
        manifest.removeAttribute("package");
        NodeList usesSdks = manifest.getElementsByTagName("uses-sdk");
        for (int i = usesSdks.getLength() - 1; i >= 0; i--) {
            usesSdks.item(i).getParentNode().removeChild(usesSdks.item(i));
        }
        expandClassNames(manifest, namespace);
        write(document, target);
    }

    private static void expandClassNames(Element element, String namespace) {
        if (COMPONENT_TAGS.contains(element.getTagName())) {
            for (String attribute : CLASS_ATTRIBUTES) {
                String value = element.getAttributeNS(ANDROID_NS, attribute);
                if (value.startsWith(".")) {
                    element.setAttributeNS(ANDROID_NS, "android:" + attribute, namespace + value);
                } else if (!value.isEmpty() && !value.contains(".") && !value.startsWith("$")) {
                    element.setAttributeNS(ANDROID_NS, "android:" + attribute, namespace + "." + value);
                }
            }
        }
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element childElement) {
                expandClassNames(childElement, namespace);
            }
        }
    }

    /**
     * Returns the name of the activity started by the launcher, declared in the specified merged manifest, or
     * <code>null</code> if there is none.
     */
    static String launcherActivity(Path manifest) {
        Element root = parse(manifest).getDocumentElement();
        for (String tag : List.of("activity", "activity-alias")) {
            NodeList activities = root.getElementsByTagName(tag);
            for (int i = 0; i < activities.getLength(); i++) {
                Element activity = (Element) activities.item(i);
                if ("false".equals(activity.getAttributeNS(ANDROID_NS, "enabled"))) {
                    continue;
                }
                NodeList filters = activity.getElementsByTagName("intent-filter");
                for (int j = 0; j < filters.getLength(); j++) {
                    Element filter = (Element) filters.item(j);
                    if (hasNamedChild(filter, "action", "android.intent.action.MAIN")
                            && hasNamedChild(filter, "category", "android.intent.category.LAUNCHER")) {
                        return activity.getAttributeNS(ANDROID_NS, "name");
                    }
                }
            }
        }
        return null;
    }

    private static boolean hasNamedChild(Element parent, String tag, String name) {
        NodeList children = parent.getElementsByTagName(tag);
        for (int i = 0; i < children.getLength(); i++) {
            if (name.equals(((Element) children.item(i)).getAttributeNS(ANDROID_NS, "name"))) {
                return true;
            }
        }
        return false;
    }

    private static Node firstElement(Element parent) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                return node;
            }
        }
        return null;
    }

    private static DocumentBuilder newDocumentBuilder() {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Document parse(Path file) {
        try {
            return newDocumentBuilder().parse(file.toFile());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot parse Android manifest " + file + ": " + e.getMessage(), e);
        }
    }

    private static void removeBlankTextNodes(Node node) {
        for (Node child = node.getFirstChild(); child != null; ) {
            Node next = child.getNextSibling();
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank()) {
                node.removeChild(child);
            } else {
                removeBlankTextNodes(child);
            }
            child = next;
        }
    }

    private static void write(Document document, Path target) {
        JkUtilsPath.createDirectories(target.getParent());
        removeBlankTextNodes(document.getDocumentElement());
        try {
            Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.transform(new DOMSource(document), new StreamResult(target.toFile()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot write " + target, e);
        }
    }

}
