package com.keyring.util;

import com.keyring.auth.AuthException;
import com.keyring.auth.Json;

import java.io.IOException;
import java.util.Map;

/** Typed access to locally persisted JSON records, parsed by {@link Json}. */
public final class JsonIn {
    private final Map<String, Object> o;

    private JsonIn(Map<String, Object> o) {
        this.o = o;
    }

    public static JsonIn parse(String text) throws IOException {
        try {
            return new JsonIn(Json.obj(Json.parse(text), "record"));
        } catch (AuthException e) {
            throw new IOException("not a valid JSON record", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static JsonIn of(Object value) throws IOException {
        if (value instanceof Map<?, ?>) {
            return new JsonIn((Map<String, Object>) value);
        }
        throw new IOException("expected a JSON object");
    }

    public Object get(String key) {
        return o.get(key);
    }

    public String str(String key) {
        return Json.str(o, key);
    }

    public String required(String key) throws IOException {
        String v = str(key);
        if (v == null) {
            throw new IOException("missing key: " + key);
        }
        return v;
    }

    public Long optLong(String key) throws IOException {
        Object v = o.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        throw new IOException("not a number: " + key);
    }

    public long requiredLong(String key) throws IOException {
        Long v = optLong(key);
        if (v == null) {
            throw new IOException("missing key: " + key);
        }
        return v;
    }

    public Double optDouble(String key) throws IOException {
        Object v = o.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        throw new IOException("not a number: " + key);
    }
}
