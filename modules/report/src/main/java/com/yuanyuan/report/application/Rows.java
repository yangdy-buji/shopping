package com.yuanyuan.report.application;

import java.util.Map;

/** MyBatis 返回 Map 时列名大小写不定。 */
final class Rows {

    private Rows() {}

    static Object get(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v != null) {
            return v;
        }
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }
}
