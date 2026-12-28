package dev.jeka.plugins.android;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JSON reader: objects are read as maps, arrays as lists, numbers as doubles.
 */
final class JsonReader {

    private final String text;

    private int pos;

    private JsonReader(String text) {
        this.text = text;
    }

    /**
     * @throws IllegalArgumentException if the text is not a JSON object. The message doesn't quote the text, which
     *                                  may hold secrets.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> readObject(String json) {
        JsonReader reader = new JsonReader(json);
        Object value = reader.value();
        reader.skipSpaces();
        if (!(value instanceof Map) || reader.pos != json.length()) {
            throw reader.invalid();
        }
        return (Map<String, Object>) value;
    }

    private Object value() {
        return switch (peek()) {
            case '{' -> object();
            case '[' -> array();
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }

    private Map<String, Object> object() {
        Map<String, Object> result = new LinkedHashMap<>();
        expect('{');
        if (peek() == '}') {
            pos++;
            return result;
        }
        while (true) {
            if (peek() != '"') {
                throw invalid();
            }
            String key = string();
            peek();
            expect(':');
            result.put(key, value());
            if (peek() == '}') {
                pos++;
                return result;
            }
            expect(',');
        }
    }

    private List<Object> array() {
        List<Object> result = new ArrayList<>();
        expect('[');
        if (peek() == ']') {
            pos++;
            return result;
        }
        while (true) {
            result.add(value());
            if (peek() == ']') {
                pos++;
                return result;
            }
            expect(',');
        }
    }

    private String string() {
        StringBuilder result = new StringBuilder();
        expect('"');
        while (true) {
            char c = next();
            if (c == '"') {
                return result.toString();
            }
            if (c != '\\') {
                result.append(c);
                continue;
            }
            char escaped = next();
            switch (escaped) {
                case 'n' -> result.append('\n');
                case 't' -> result.append('\t');
                case 'r' -> result.append('\r');
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case '"', '\\', '/' -> result.append(escaped);
                case 'u' -> {
                    if (pos + 4 > text.length()) {
                        throw invalid();
                    }
                    try {
                        result.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                    } catch (NumberFormatException e) {
                        throw invalid();
                    }
                    pos += 4;
                }
                default -> throw invalid();
            }
        }
    }

    private Object literal(String name, Object value) {
        if (!text.startsWith(name, pos)) {
            throw invalid();
        }
        pos += name.length();
        return value;
    }

    private Double number() {
        int start = pos;
        while (pos < text.length() && "+-.eE0123456789".indexOf(text.charAt(pos)) >= 0) {
            pos++;
        }
        try {
            return Double.valueOf(text.substring(start, pos));
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private void skipSpaces() {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
    }

    // The next character that is not a space, not consumed
    private char peek() {
        skipSpaces();
        if (pos >= text.length()) {
            throw invalid();
        }
        return text.charAt(pos);
    }

    private char next() {
        if (pos >= text.length()) {
            throw invalid();
        }
        return text.charAt(pos++);
    }

    private void expect(char c) {
        if (next() != c) {
            throw invalid();
        }
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid JSON at character " + pos);
    }

    /**
     * Returns the text as a JSON string, with its quotes.
     */
    static String quote(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                result.append('\\').append(c);
            } else if (c < ' ') {
                result.append(String.format("\\u%04x", (int) c));
            } else {
                result.append(c);
            }
        }
        return result.append('"').toString();
    }

}
