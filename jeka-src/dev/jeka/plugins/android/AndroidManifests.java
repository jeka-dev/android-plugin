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
