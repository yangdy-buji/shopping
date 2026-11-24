package com.yuanyuan.b2b.api;

/** 双语字段（JSON 形如 {"en": …, "zh": …}）。 */
public record Bilingual(String en, String zh) {

    /** 中英文两边去掉首尾空白后都非空才算完整。 */
    public boolean complete() {
        return en != null && !en.strip().isEmpty() && zh != null && !zh.strip().isEmpty();
    }
}
