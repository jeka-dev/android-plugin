package dev.jeka.plugins.android;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Summarizes a uiautomator dump: one line per view showing a text, a description or an id, or clickable, with the
 * center to tap.
 */
final class UiDumps {

    private static final Pattern BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]");

    private UiDumps() {
    }

    static List<String> summary(String xml) {
        NodeList nodes;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            nodes = factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                    .getElementsByTagName("node");
        } catch (Exception e) {
            throw new IllegalStateException("Cannot parse the UI dump: " + e.getMessage(), e);
        }
        List<String> result = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            String text = node.getAttribute("text");
            String description = node.getAttribute("content-desc");
            String id = node.getAttribute("resource-id");
            boolean clickable = "true".equals(node.getAttribute("clickable"));
            if (text.isEmpty() && description.isEmpty() && id.isEmpty() && !clickable) {
                continue;
            }
            Matcher bounds = BOUNDS.matcher(node.getAttribute("bounds"));
            String center = "?";
            if (bounds.matches()) {
                int x = (Integer.parseInt(bounds.group(1)) + Integer.parseInt(bounds.group(3))) / 2;
                int y = (Integer.parseInt(bounds.group(2)) + Integer.parseInt(bounds.group(4))) / 2;
                center = x + "," + y;
            }
            String className = node.getAttribute("class");
            StringBuilder line = new StringBuilder("tap=").append(center).append("  ")
                    .append(className.substring(className.lastIndexOf('.') + 1));
            if (!text.isEmpty()) {
                line.append("  text=\"").append(text).append('"');
            }
            if (!description.isEmpty()) {
                line.append("  desc=\"").append(description).append('"');
            }
            if (!id.isEmpty()) {
                line.append("  id=").append(id);
            }
            if (clickable) {
                line.append("  clickable");
            }
            result.add(line.toString());
        }
        return result;
    }

}
