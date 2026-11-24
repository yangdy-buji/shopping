package com.yuanyuan.b2b.api;

import java.util.List;
import java.util.Objects;

/**
 * 商品展示内容（b2b_listing.content JSON）。各字段不为 null：缺失的双语文字归一为空串、列表归一为空列表，全空的规格行去掉。
 * moq / sample / leadTime / documents 为空时站点显示“Confirmed per inquiry / 按询盘确认”；moqQty 为空表示没有数字起订量。
 * 不含价格、库存、供应商与货源链接。
 */
public record ListingContent(
        Bilingual title,
        Bilingual shortText,
        Bilingual description,
        Bilingual badge,
        BilingualList highlights,
        BilingualList tags,
        Bilingual useCases,
        List<SpecRow> specs,
        Bilingual customization,
        BilingualList customOptions,
        BilingualList packaging,
        Bilingual moq,
        Bilingual sample,
        Bilingual leadTime,
        Bilingual documents,
        Integer moqQty) {

    public ListingContent {
        title = text(title);
        shortText = text(shortText);
        description = text(description);
        badge = text(badge);
        highlights = list(highlights);
        tags = list(tags);
        useCases = text(useCases);
        specs = specs == null
                ? List.of()
                : specs.stream()
                        .filter(Objects::nonNull)
                        .filter(r -> !r.blank())
                        .toList();
        customization = text(customization);
        customOptions = list(customOptions);
        packaging = list(packaging);
        moq = text(moq);
        sample = text(sample);
        leadTime = text(leadTime);
        documents = text(documents);
    }

    /** 没有任何内容的展示内容（存量数据缺列时用）。 */
    public static ListingContent empty() {
        return new ListingContent(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    static Bilingual text(Bilingual b) {
        return b == null ? new Bilingual("", "") : new Bilingual(strip(b.en()), strip(b.zh()));
    }

    private static String strip(String s) {
        return s == null ? "" : s.strip();
    }

    private static BilingualList list(BilingualList l) {
        return l == null ? BilingualList.EMPTY : l;
    }
}
