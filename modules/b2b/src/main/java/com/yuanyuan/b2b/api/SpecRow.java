package com.yuanyuan.b2b.api;

/** 一行规格（名称与取值都是双语）。 */
public record SpecRow(Bilingual name, Bilingual value) {

    public SpecRow {
        name = ListingContent.text(name);
        value = ListingContent.text(value);
    }

    boolean blank() {
        return (name.en() + name.zh() + value.en() + value.zh()).isBlank();
    }
}
