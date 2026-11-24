package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingPublishCheck;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.product.api.ProductStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 展示内容能否发布（设计 22-B2B 贸易站 §4.1 “发布前置条件”）：后台展示与执行共用这一处判定。
 * 不放行站点快照契约（snapshot.schema.json）会拒绝的内容：标题双语、图片 1–8 张且格式受支持、规格名双语非空。
 */
public final class ListingPublishPolicy {

    private static final String PREFIX = "b2b.listing.reason.";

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

    /** 展示图最多几张（设计 §4.1：1–8 张）。 */
    public static final int MAX_IMAGES = 8;

    private static final Pattern IMAGE_KEY = Pattern.compile(".+\\.(webp|jpg|jpeg|png)");

    private ListingPublishPolicy() {}

    /**
     * @param products 关联产品的当前状态
     * @param blockedHits 命中的违禁词（{@link #texts} 的全部文字）
     */
    public record Facts(
            ListingContent content,
            List<MediaItem> media,
            boolean categoryEnabled,
            List<ProductStatus> products,
            List<String> blockedHits) {

        public Facts {
            content = content == null ? ListingContent.empty() : content;
            media = media == null ? List.of() : List.copyOf(media);
            products = products == null ? List.of() : List.copyOf(products);
            blockedHits = blockedHits == null ? List.of() : List.copyOf(blockedHits);
        }
    }

    public static ListingPublishCheck check(Facts f) {
        List<String> reasons = new ArrayList<>();
        ListingContent c = f.content();
        add(reasons, !c.title().complete(), TITLE);
        add(reasons, !c.description().complete(), DESCRIPTION);
        add(reasons, !c.shortText().complete(), SHORT);
        add(reasons, !f.categoryEnabled(), CATEGORY);
        add(reasons, !imagesOk(f.media()), IMAGE);
        add(reasons, f.media().stream().anyMatch(m -> !m.alt().complete()), IMAGE_ALT);
        add(reasons, !specsOk(c.specs()), SPECS);
        add(reasons, f.products().isEmpty(), NO_PRODUCT);
        add(reasons, f.products().contains(ProductStatus.BLOCKED), PRODUCT_BLOCKED);
        add(reasons, !f.products().isEmpty() && !f.products().contains(ProductStatus.ACTIVE), PRODUCT_NOT_ACTIVE);
        add(reasons, !f.blockedHits().isEmpty(), BLOCKED_TERM);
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
        if (media != null) {
            media.forEach(m -> add(out, m.alt()));
        }
        return out;
    }

    /** 图片 key 的扩展名是否站点支持。 */
    public static boolean supportedImage(String objectKey) {
        return objectKey != null && IMAGE_KEY.matcher(objectKey).matches();
    }

    private static boolean imagesOk(List<MediaItem> media) {
        return !media.isEmpty()
                && media.size() <= MAX_IMAGES
                && media.stream().allMatch(m -> supportedImage(m.objectKey()));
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
