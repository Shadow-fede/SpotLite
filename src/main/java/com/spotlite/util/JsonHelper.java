package com.spotlite.util;

import java.util.*;

/**
 * Lightweight, zero-dependency JSON parser and serializer in pure Java.
 * Handles objects, arrays, strings (with escapes), numbers, booleans, and null.
 */
public class JsonHelper {

    public interface JsonValue {
        String toJsonString();
        String toPrettyString(int indent);
    }

    public static class JsonObject implements JsonValue {
        private final Map<String, Object> map = new LinkedHashMap<>();

        public void put(String key, Object val) {
            map.put(key, val);
        }

        public Object get(String key) {
            return map.get(key);
        }

        public boolean has(String key) {
            return map.containsKey(key);
        }

        public String getString(String key, String def) {
            Object v = map.get(key);
            return (v instanceof String) ? (String) v : (v != null ? v.toString() : def);
        }

        public long getLong(String key, long def) {
            Object v = map.get(key);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v instanceof String) {
                try { return Long.parseLong((String) v); } catch (Exception ignored) {}
            }
            return def;
        }

        public int getInt(String key, int def) {
            return (int) getLong(key, def);
        }

        public boolean getBoolean(String key, boolean def) {
            Object v = map.get(key);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof String) return Boolean.parseBoolean((String) v);
            return def;
        }

        public JsonObject getObject(String key) {
            Object v = map.get(key);
            return (v instanceof JsonObject) ? (JsonObject) v : null;
        }

        public JsonArray getArray(String key) {
            Object v = map.get(key);
            return (v instanceof JsonArray) ? (JsonArray) v : null;
        }

        public Map<String, Object> getMap() {
            return map;
        }

        @Override
        public String toJsonString() {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (!first) sb.append(",");
                first = false;
                sb.append(escapeString(entry.getKey())).append(":");
                sb.append(valueToJson(entry.getValue()));
            }
            sb.append("}");
            return sb.toString();
        }

        @Override
        public String toPrettyString(int indent) {
            String pad = "  ".repeat(indent);
            String padInner = "  ".repeat(indent + 1);
            StringBuilder sb = new StringBuilder("{\n");
            boolean first = true;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (!first) sb.append(",\n");
                first = false;
                sb.append(padInner).append(escapeString(entry.getKey())).append(": ");
                sb.append(valueToPretty(entry.getValue(), indent + 1));
            }
            sb.append("\n").append(pad).append("}");
            return sb.toString();
        }
    }

    public static class JsonArray implements JsonValue, Iterable<Object> {
        private final List<Object> list = new ArrayList<>();

        public void add(Object val) {
            list.add(val);
        }

        public int size() {
            return list.size();
        }

        public Object get(int i) {
            return list.get(i);
        }

        public JsonObject getObject(int i) {
            Object o = list.get(i);
            return (o instanceof JsonObject) ? (JsonObject) o : null;
        }

        public String getString(int i) {
            Object o = list.get(i);
            return (o != null) ? o.toString() : null;
        }

        public List<Object> getList() {
            return list;
        }

        @Override
        public Iterator<Object> iterator() {
            return list.iterator();
        }

        @Override
        public String toJsonString() {
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object item : list) {
                if (!first) sb.append(",");
                first = false;
                sb.append(valueToJson(item));
            }
            sb.append("]");
            return sb.toString();
        }

        @Override
        public String toPrettyString(int indent) {
            if (list.isEmpty()) return "[]";
            String pad = "  ".repeat(indent);
            String padInner = "  ".repeat(indent + 1);
            StringBuilder sb = new StringBuilder("[\n");
            boolean first = true;
            for (Object item : list) {
                if (!first) sb.append(",\n");
                first = false;
                sb.append(padInner).append(valueToPretty(item, indent + 1));
            }
            sb.append("\n").append(pad).append("]");
            return sb.toString();
        }
    }

    public static Object parse(String json) {
        if (json == null) return null;
        String trimmed = json.trim();
        if (trimmed.isEmpty()) return null;
        return new Parser(trimmed).parseValue();
    }

    public static JsonObject parseObject(String json) {
        Object res = parse(json);
        return (res instanceof JsonObject) ? (JsonObject) res : null;
    }

    public static JsonArray parseArray(String json) {
        Object res = parse(json);
        return (res instanceof JsonArray) ? (JsonArray) res : null;
    }

    public static String escapeString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 32) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    private static String valueToJson(Object val) {
        if (val == null) return "null";
        if (val instanceof JsonValue) return ((JsonValue) val).toJsonString();
        if (val instanceof String) return escapeString((String) val);
        if (val instanceof Number || val instanceof Boolean) return val.toString();
        if (val instanceof Map<?, ?> m) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                obj.put(e.getKey().toString(), e.getValue());
            }
            return obj.toJsonString();
        }
        if (val instanceof Collection<?> c) {
            JsonArray arr = new JsonArray();
            for (Object o : c) arr.add(o);
            return arr.toJsonString();
        }
        return escapeString(val.toString());
    }

    private static String valueToPretty(Object val, int indent) {
        if (val == null) return "null";
        if (val instanceof JsonValue) return ((JsonValue) val).toPrettyString(indent);
        if (val instanceof String) return escapeString((String) val);
        if (val instanceof Number || val instanceof Boolean) return val.toString();
        if (val instanceof Map<?, ?> m) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                obj.put(e.getKey().toString(), e.getValue());
            }
            return obj.toPrettyString(indent);
        }
        if (val instanceof Collection<?> c) {
            JsonArray arr = new JsonArray();
            for (Object o : c) arr.add(o);
            return arr.toPrettyString(indent);
        }
        return escapeString(val.toString());
    }

    private static class Parser {
        private final String src;
        private int pos = 0;

        Parser(String src) {
            this.src = src;
        }

        Object parseValue() {
            skipWhitespace();
            if (pos >= src.length()) return null;
            char c = src.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't' || c == 'f') return parseBoolean();
            if (c == 'n') return parseNull();
            if (c == '-' || Character.isDigit(c)) return parseNumber();
            throw new IllegalArgumentException("Carattere inatteso a pos " + pos + ": " + c);
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private JsonObject parseObject() {
            JsonObject obj = new JsonObject();
            pos++; // skip '{'
            skipWhitespace();
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
                return obj;
            }
            while (pos < src.length()) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                if (pos >= src.length() || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Atteso ':' a pos " + pos);
                }
                pos++; // skip ':'
                Object val = parseValue();
                obj.put(key, val);
                skipWhitespace();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                } else if (pos < src.length() && src.charAt(pos) == '}') {
                    pos++;
                    break;
                } else {
                    break;
                }
            }
            return obj;
        }

        private JsonArray parseArray() {
            JsonArray arr = new JsonArray();
            pos++; // skip '['
            skipWhitespace();
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
                return arr;
            }
            while (pos < src.length()) {
                Object val = parseValue();
                arr.add(val);
                skipWhitespace();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                } else if (pos < src.length() && src.charAt(pos) == ']') {
                    pos++;
                    break;
                } else {
                    break;
                }
            }
            return arr;
        }

        private String parseString() {
            if (src.charAt(pos) != '"') throw new IllegalArgumentException("Atteso '\"' a pos " + pos);
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= src.length()) break;
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 <= src.length()) {
                                String hex = src.substring(pos, pos + 4);
                                pos += 4;
                                sb.append((char) Integer.parseInt(hex, 16));
                            }
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Booleano non valido a pos " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("Null non valido a pos " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            boolean isFloating = false;
            if (src.charAt(pos) == '-') pos++;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (Character.isDigit(c)) {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+') {
                    isFloating = true;
                    pos++;
                } else {
                    break;
                }
            }
            String sub = src.substring(start, pos);
            if (isFloating) {
                return Double.parseDouble(sub);
            } else {
                long l = Long.parseLong(sub);
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
                    return (int) l;
                }
                return l;
            }
        }
    }
}
