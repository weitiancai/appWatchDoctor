package com.appwatchdoctor.web;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Normalizes JDBC rows (H2 upper-case column names, java.sql types) for JSON responses. */
public final class Json {

    private Json() {}

    public static Map<String, Object> row(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (src == null) return out;
        for (var e : src.entrySet()) {
            out.put(e.getKey().toLowerCase(), conv(e.getValue()));
        }
        return out;
    }

    public static List<Map<String, Object>> rows(List<Map<String, Object>> src) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (src == null) return out;
        for (Map<String, Object> m : src) out.add(row(m));
        return out;
    }

    public static Object conv(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp ts) return ts.toLocalDateTime().toString();
        if (v instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (v instanceof LocalDateTime t) return t.toString();
        if (v instanceof LocalDate d) return d.toString();
        if (v instanceof Number || v instanceof Boolean || v instanceof String) return v;
        if (v instanceof java.sql.Clob clob) {
            try {
                return clob.getSubString(1, (int) clob.length());
            } catch (Exception e) {
                return null;
            }
        }
        return String.valueOf(v);
    }
}
