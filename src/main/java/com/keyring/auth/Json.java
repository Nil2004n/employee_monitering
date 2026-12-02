package com.keyring.auth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tiny tolerant JSON reader (objects, arrays, strings, numbers, literals). */
public final class Json {
    private Json() {}

    public static Object parse(String text) throws AuthException {
        try {
            int[] pos = {0};
            skipWs(text, pos);
            Object v = value(text, pos);
            skipWs(text, pos);
            if (pos[0] != text.length()) {
                throw new IllegalArgumentException("trailing data");
            }
            return v;
        } catch (RuntimeException | java.io.IOError e) {
            throw new AuthException("invalid JSON from server", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object v, String what) throws AuthException {
        if (v instanceof Map) {
            return (Map<String, Object>) v;
        }
        throw new AuthException("expected JSON object for " + what);
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object v, String what) throws AuthException {
        if (v instanceof List) {
            return (List<Object>) v;
        }
        throw new AuthException("expected JSON array for " + what);
    }

    public static String str(Map<String, Object> o, String key) {
        Object v = o.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static void skipWs(String t, int[] p) {
        while (p[0] < t.length() && Character.isWhitespace(t.charAt(p[0]))) {
            p[0]++;
        }
    }

    private static Object value(String t, int[] p) {
        skipWs(t, p);
        char c = t.charAt(p[0]);
        if (c == '{') {
            return object(t, p);
        }
        if (c == '[') {
            return array(t, p);
        }
        if (c == '"') {
            return string(t, p);
        }
        int s = p[0];
        while (p[0] < t.length() && ",]}".indexOf(t.charAt(p[0])) < 0
                && !Character.isWhitespace(t.charAt(p[0]))) {
            p[0]++;
        }
        String tok = t.substring(s, p[0]);
        if ("null".equals(tok)) {
            return null;
        }
        if ("true".equals(tok)) {
            return Boolean.TRUE;
        }
        if ("false".equals(tok)) {
            return Boolean.FALSE;
        }
        try {
            return Long.parseLong(tok);
        } catch (NumberFormatException e) {
            try {
                return Double.parseDouble(tok);
            } catch (NumberFormatException e2) {
                return tok;
            }
        }
    }

    private static Map<String, Object> object(String t, int[] p) {
        Map<String, Object> m = new LinkedHashMap<>();
        p[0]++; // {
        skipWs(t, p);
        if (t.charAt(p[0]) == '}') {
            p[0]++;
            return m;
        }
        while (true) {
            skipWs(t, p);
            String k = string(t, p);
            skipWs(t, p);
            p[0]++; // :
            m.put(k, value(t, p));
            skipWs(t, p);
            char c = t.charAt(p[0]++);
            if (c == '}') {
                return m;
            }
            if (c != ',') {
                throw new IllegalArgumentException("bad object");
            }
        }
    }

    private static List<Object> array(String t, int[] p) {
        List<Object> l = new ArrayList<>();
        p[0]++; // [
        skipWs(t, p);
        if (t.charAt(p[0]) == ']') {
            p[0]++;
            return l;
        }
        while (true) {
            l.add(value(t, p));
            skipWs(t, p);
            char c = t.charAt(p[0]++);
            if (c == ']') {
                return l;
            }
            if (c != ',') {
                throw new IllegalArgumentException("bad array");
            }
        }
    }

    private static String string(String t, int[] p) {
        p[0]++; // opening quote
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = t.charAt(p[0]++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                char e = t.charAt(p[0]++);
                switch (e) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(t.substring(p[0], p[0] + 4), 16));
                        p[0] += 4;
                    }
                    default -> sb.append(e);
                }
            } else {
                sb.append(c);
            }
        }
    }
}
