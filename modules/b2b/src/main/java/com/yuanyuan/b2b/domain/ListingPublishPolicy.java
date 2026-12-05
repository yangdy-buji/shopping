package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingPublishCheck;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.product.api.ProductStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 展示内容能否发布（设计 22-B2B 贸易站 §4.1 “发布前置条件”）：后台展示与执行共用这一处判定。
 * 不放行站点快照契约（snapshot.schema.json）会拒绝的内容：标题双语、类目有封面、图片 1–8 张且 key 有效、规格名双语非空。
 */
public final class ListingPublishPolicy {

    private static final String PREFIX = "B2B_LISTING_NOT_PUBLISHABLE.";

    public static final String TITLE = PREFIX + "title";
    public static final String DESCRIPTION = PREFIX + "description";
    public static final String SHORT = PREFIX + "short";
    public static final String CATEGORY = PREFIX + "category";
    public static final String IMAGE = PREFIX + "image";
    public static final String IMAGE_ALT = PREFIX + "imageAlt";
    public static final String SPECS = PREFIX + "specs";
    public static final String NO_PRODUCT = PREFIX + "noProduct";
    public static final String PRODUCT_BLOCKED = PREFIX + "productBlocked";
    public static final String PRODUCT_NOT_ACTIVE = PREFIX + "productNotActive";
    public static final String BLOCKED_TERM = PREFIX + "blockedTerm";
    /** 链接名被站点旧跳转占用（{@link ReservedSlugs}）。 */
    public static final String SLUG_RESERVED = PREFIX + "slugReserved";
    /** 内容红线（agent 的 ContentGuardApi，开关 agent.content-guard 打开时才查）。 */
    public static final String CONTENT_GUARD = PREFIX + "contentGuard";
    /** 可选款式的款名缺一种语言（b2b-#44）。 */
    public static final String VARIANT_NAME = PREFIX + "variantName";
    /** 详情长图缺替代文本（b2b-#44）。 */
    public static final String DETAIL_IMAGE_ALT = PREFIX + "detailImageAlt";
    /** 成分表只填了一种语言（b2b-#44）。 */
    public static final String INGREDIENTS = PREFIX + "ingredients";

    /** 展示图最多几张（设计 §4.1：1–8 张）。 */
    public static final int MAX_IMAGES = 8;

    private ListingPublishPolicy() {}

    /**
     * @param categoryReady 类目启用且完整（{@link CategoryRules}）
     * @param products 关联产品的当前状态；产品库里查不到的为 null
     * @param blockedHits 命中的违禁词（{@link #texts} 的全部文字）
     * @param guardHits 内容红线检查的命中（违规代码；开关关闭或没有命中为空）
     * @param slug 链接名
     */
    public record Facts(
            ListingContent content,
            List<MediaItem> media,
            boolean categoryReady,
            List<ProductStatus> products,
            List<String> blockedHits,
            List<String> guardHits,
            String slug) {

        public Facts(
                ListingContent content,
                List<MediaItem> media,
                boolean categoryReady,
                List<ProductStatus> products,
                List<String> blockedHits) {
            this(content, media, categoryReady, products, blockedHits, List.of());
        }

        public Facts(
                ListingContent content,
                List<MediaItem> media,
                boolean categoryReady,
                List<ProductStatus> products,
                List<String> blockedHits,
                List<String> guardHits) {
            this(content, media, categoryReady, products, blockedHits, guardHits, null);
        }

        public Facts {
            content = content == null ? ListingContent.empty() : content;
            media = media == null ? List.of() : List.copyOf(media);
            products = products == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(products));
            blockedHits = blockedHits == null ? List.of() : List.copyOf(blockedHits);
            guardHits = guardHits == null ? List.of() : List.copyOf(guardHits);
        }
    }

    public static ListingPublishCheck check(Facts f) {
        List<String> reasons = new ArrayList<>();
        ListingContent c = f.content();
        add(reasons, !c.title().complete(), TITLE);
        add(reasons, !c.description().complete(), DESCRIPTION);
        add(reasons, !c.shortText().complete(), SHORT);
        add(reasons, !f.categoryReady(), CATEGORY);
        add(reasons, !imagesOk(f.media()), IMAGE);
        add(reasons, f.media().stream().anyMatch(m -> !m.alt().complete()), IMAGE_ALT);
        add(reasons, !specsOk(c.specs()), SPECS);
        add(reasons, f.products().isEmpty() || f.products().contains(null), NO_PRODUCT);
        add(reasons, f.products().contains(ProductStatus.BLOCKED), PRODUCT_BLOCKED);
        add(reasons, !f.products().isEmpty() && !f.products().contains(ProductStatus.ACTIVE), PRODUCT_NOT_ACTIVE);
        add(reasons, !f.blockedHits().isEmpty(), BLOCKED_TERM);
        add(reasons, !f.guardHits().isEmpty(), CONTENT_GUARD);
        add(reasons, ReservedSlugs.redirected(f.slug()), SLUG_RESERVED);
        add(reasons, c.variants().stream().anyMatch(v -> !v.name().complete()), VARIANT_NAME);
        add(reasons, c.detailImages().stream().anyMatch(m -> !m.alt().complete()), DETAIL_IMAGE_ALT);
        add(reasons, halfFilled(c.ingredients()), INGREDIENTS);
        return new ListingPublishCheck(reasons.isEmpty(), reasons);
    }

    /** 违禁词检查覆盖的全部文字（两种语言、每个字段、图片替代文本）。 */
    public static List<String> texts(ListingContent c, List<MediaItem> media) {
        List<String> out = new ArrayList<>();
        for (Bilingual b : List.of(
                c.title(),
                c.shortText(),
                c.description(),
                c.badge(),
                c.useCases(),
                c.customization(),
                c.moq(),
                c.sample(),
                c.leadTime(),
                c.documents())) {
            add(out, b);
        }
        for (BilingualList l : List.of(c.highlights(), c.tags(), c.customOptions(), c.packaging())) {
            out.addAll(l.en());
            out.addAll(l.zh());
        }
        for (SpecRow r : c.specs()) {
            add(out, r.name());
            add(out, r.value());
        }
        if (!c.ingredients().en().isBlank() || !c.ingredients().zh().isBlank()) {
            add(out, c.ingredients());
        }
        c.variants().forEach(v -> add(out, v.name()));
        c.detailImages().forEach(m -> add(out, m.alt()));
        if (media != null) {
            media.forEach(m -> add(out, m.alt()));
        }
        return out;
    }

    /** 只填了一种语言（成分表可以两边都空，不能只有一边）。 */
    private static boolean halfFilled(Bilingual b) {
        return b.en().isBlank() != b.zh().isBlank();
    }

    private static boolean imagesOk(List<MediaItem> media) {
        return !media.isEmpty()
                && media.size() <= MAX_IMAGES
                && media.stream().allMatch(m -> MediaKeys.valid(m.objectKey()));
    }

    private static boolean specsOk(List<SpecRow> specs) {
        return !specs.isEmpty()
                && specs.stream().allMatch(r -> r.name().complete() && r.value().complete());
    }

    private static void add(List<String> reasons, boolean failed, String key) {
        if (failed) {
            reasons.add(key);
        }
    }

    private static void add(List<String> out, Bilingual b) {
        out.add(b.en());
        out.add(b.zh());
    }
}
