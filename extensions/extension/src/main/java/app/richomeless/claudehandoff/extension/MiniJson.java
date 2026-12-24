package app.richomeless.claudehandoff.extension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal tolerant JSON parser/serializer in pure Java.
 *
 * <p>Why not org.json: it exists in the Android framework but not on a plain
 * JVM, so using it would make the snapshot converter untestable without the
 * Android SDK. This parser has no dependencies, runs identically in the
 * extension and in JVM tests, preserves object key order, and keeps numbers
 * in their raw textual form so tool Request JSON re-serializes verbatim.
 *
 * <p>Values map to: {@code Map<String,Object>} (LinkedHashMap),
 * {@code List<Object>}, {@code String}, {@link Num}, {@code Boolean}, null.
 * Parsing is tolerant of surrounding whitespace and a UTF-8 BOM; anything
 * structurally invalid raises {@link IllegalArgumentException} with the
 * offset, and callers preserve the raw text instead of dropping it.
 */
public final class MiniJson {

    private MiniJson() {
    }

    /** A JSON number kept exactly as written in the source. */
    public static final class Num {
        public final String raw;

        public Num(String raw) {
            this.raw = raw;
        }

        public long asLong(long fallback) {
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                try {
                    return (long) Double.parseDouble(raw);
                } catch (NumberFormatException e2) {
                    return fallback;
                }
            }
        }

        @Override
        public String toString() {
            return raw;
        }
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("null JSON text");
        }
        Parser parser = new Parser(text);
        parser.skipWhitespaceAndBom();
        Object value = parser.parseValue();
        parser.skipWhitespaceAndBom();
        if (!parser.atEnd()) {
            throw parser.error("trailing characters");
        }
        return value;
    }

    /** Pretty-prints a parsed value with two-space indent, keys in order. */
    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder();
        writeValue(out, value, 0);
        return out.toString();
    }

    private static void writeValue(StringBuilder out, Object value, int depth) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String) {
            writeString(out, (String) value);
        } else if (value instanceof Num || value instanceof Boolean) {
            out.append(value.toString());
        } else if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            if (map.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append("{\n");
            boolean first = true;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (!first) {
                    out.append(",\n");
                }
                first = false;
                indent(out, depth + 1);
                writeString(out, entry.getKey());
                out.append(": ");
                writeValue(out, entry.getValue(), depth + 1);
            }
            out.append('\n');
            indent(out, depth);
            out.append('}');
        } else if (value instanceof List) {
            List<?> list = (List<?>) value;
            if (list.isEmpty()) {
                out.append("[]");
                return;
            }
            out.append("[\n");
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    out.append(",\n");
                }
                first = false;
                indent(out, depth + 1);
                writeValue(out, item, depth + 1);
            }
            out.append('\n');
            indent(out, depth);
            out.append(']');
        } else {
            writeString(out, String.valueOf(value));
        }
    }

    private static void indent(StringBuilder out, int depth) {
        for (int i = 0; i < depth; i++) {
            out.append("  ");
        }
    }

    private static void writeString(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
    }

    // ---- typed accessors used by the converter ----

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asArray(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }

    public static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }

    public static String stringField(Map<String, Object> map, String key) {
        return map == null ? null : asString(map.get(key));
    }

    public static long longField(Map<String, Object> map, String key, long fallback) {
        if (map == null) {
            return fallback;
        }
        Object value = map.get(key);
        if (value instanceof Num) {
            return ((Num) value).asLong(fallback);
        }
        if (value instanceof String) {
            try {
                return Long.parseLong(((String) value).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }

    public static boolean boolField(Map<String, Object> map, String key, boolean fallback) {
        if (map == null) {
            return fallback;
        }
        Object value = map.get(key);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private static final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        boolean atEnd() {
            return pos >= text.length();
        }

        IllegalArgumentException error(String what) {
            return new IllegalArgumentException(what + " at offset " + pos);
        }

        void skipWhitespaceAndBom() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\uFEFF') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            if (atEnd()) {
                throw error("unexpected end of input");
            }
            char c = text.charAt(pos);
            switch (c) {
                case '{': return parseObject();
                case '[': return parseArray();
                case '"': return parseString();
                case 't': expectLiteral("true"); return Boolean.TRUE;
                case 'f': expectLiteral("false"); return Boolean.FALSE;
                case 'n': expectLiteral("null"); return null;
                default: return parseNumber();
            }
        }

        private void expectLiteral(String literal) {
            if (!text.regionMatches(pos, literal, 0, literal.length())) {
                throw error("expected " + literal);
            }
            pos += literal.length();
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++; // {
            skipWhitespaceAndBom();
            if (!atEnd() && text.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespaceAndBom();
                if (atEnd() || text.charAt(pos) != '"') {
                    throw error("expected object key");
                }
                String key = parseString();
                skipWhitespaceAndBom();
                if (atEnd() || text.charAt(pos) != ':') {
                    throw error("expected ':'");
                }
                pos++;
                skipWhitespaceAndBom();
                map.put(key, parseValue());
                skipWhitespaceAndBom();
                if (atEnd()) {
                    throw error("unterminated object");
                }
                char c = text.charAt(pos++);
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw error("expected ',' or '}'");
                }
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            pos++; // [
            skipWhitespaceAndBom();
            if (!atEnd() && text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                skipWhitespaceAndBom();
                list.add(parseValue());
                skipWhitespaceAndBom();
                if (atEnd()) {
                    throw error("unterminated array");
                }
                char c = text.charAt(pos++);
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw error("expected ',' or ']'");
                }
            }
        }

        private String parseString() {
            StringBuilder out = new StringBuilder();
            pos++; // opening quote
            while (true) {
                if (atEnd()) {
                    throw error("unterminated string");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (atEnd()) {
                    throw error("unterminated escape");
                }
                char esc = text.charAt(pos++);
                switch (esc) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u': out.append(parseUnicodeEscape()); break;
                    default: throw error("bad escape \\" + esc);
                }
            }
        }

        private char[] parseUnicodeEscape() {
            int first = parseHex4();
            // Combine a surrogate pair when present.
            if (Character.isHighSurrogate((char) first)
                    && pos + 6 <= text.length()
                    && text.charAt(pos) == '\\' && text.charAt(pos + 1) == 'u') {
                int saved = pos;
                pos += 2;
                int second = parseHex4();
                if (Character.isLowSurrogate((char) second)) {
                    return new char[]{(char) first, (char) second};
                }
                pos = saved;
            }
            return new char[]{(char) first};
        }

        private int parseHex4() {
            if (pos + 4 > text.length()) {
                throw error("short \\u escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(text.charAt(pos++), 16);
                if (digit < 0) {
                    throw error("bad hex digit");
                }
                value = (value << 4) | digit;
            }
            return value;
        }

        private Num parseNumber() {
            int start = pos;
            if (!atEnd() && text.charAt(pos) == '-') {
                pos++;
            }
            while (!atEnd()) {
                char c = text.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E'
                        || c == '+' || c == '-') {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                throw error("unexpected character");
            }
            return new Num(text.substring(start, pos));
        }
    }
}
