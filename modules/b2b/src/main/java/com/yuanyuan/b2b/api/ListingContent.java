package com.yuanyuan.b2b.api;

import java.util.List;
import java.util.Objects;

/**
 * 商品展示内容（b2b_listing.content JSON）。各字段不为 null：缺失的双语文字归一为空串、列表归一为空列表，全空的规格行去掉。
 * moq / sample / leadTime / documents 为空时站点显示“Confirmed per inquiry / 按询盘确认”；moqQty 为空表示没有数字起订量。
 * 不含价格、库存、供应商与货源链接。
 *
 * <p>ingredients（成分表长文字）、variants（页内“可选款式”，每款对应本商品关联的一个产品）、detailImages（详情长图，按顺序）
 * 是 2026-12 化妆品规格表导入时补的（b2b-#44），没有内容时为空串 / 空列表，快照里不出现。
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
        Integer moqQty,
        Bilingual ingredients,
        List<VariantItem> variants,
        List<MediaItem> detailImages) {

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
        ingredients = text(ingredients);
        variants = variants == null
                ? List.of()
                : variants.stream().filter(Objects::nonNull).toList();
        detailImages = detailImages == null
                ? List.of()
                : detailImages.stream().filter(Objects::nonNull).toList();
    }

    /** 没有成分、可选款式与详情长图的展示内容（b2b-#44 之前的字段）。 */
    public ListingContent(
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
        this(
                title,
                shortText,
                description,
                badge,
                highlights,
                tags,
                useCases,
                specs,
                customization,
                customOptions,
                packaging,
                moq,
                sample,
                leadTime,
                documents,
                moqQty,
                null,
                null,
                null);
    }

    /** 换掉可选款式（导入时产品建好后回填产品 id）。 */
    public ListingContent withVariants(List<VariantItem> list) {
        return new ListingContent(
                title,
                shortText,
                description,
                badge,
                highlights,
                tags,
                useCases,
                specs,
                customization,
                customOptions,
                packaging,
                moq,
                sample,
                leadTime,
                documents,
                moqQty,
                ingredients,
                list,
                detailImages);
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
