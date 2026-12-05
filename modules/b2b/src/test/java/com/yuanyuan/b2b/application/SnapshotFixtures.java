package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.api.VariantItem;
import com.yuanyuan.b2b.infrastructure.CategoryRepository.CategoryRow;
import com.yuanyuan.b2b.infrastructure.KbRepository.PublishedRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.MediaRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.b2b.infrastructure.RedirectRepository.RedirectRow;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.product.api.ProductStatus;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 快照单测用的数据。 */
final class SnapshotFixtures {

    private SnapshotFixtures() {}

    static Bilingual bi(String en, String zh) {
        return new Bilingual(en, zh);
    }

    static String mediaKey(String objectKey) {
        return "media/" + Hashes.sha256Hex(objectKey) + ".webp";
    }

    static ListingContent content(Bilingual title) {
        return new ListingContent(
                title,
                bi("Short", "短"),
                bi("Description", "描述"),
                bi("Custom", "可定制"),
                new BilingualList(List.of("Any shape"), List.of("任意造型")),
                null,
                bi("Events", "活动"),
                List.of(new SpecRow(bi("Material", "材质"), bi("Iron", "铁"))),
                null,
                null,
                new BilingualList(List.of("Opp bag"), List.of("OPP 袋")),
                null,
                null,
                null,
                null,
                null);
    }

    static ListingContent withExtras(
            ListingContent c, Bilingual ingredients, List<VariantItem> variants, List<MediaItem> detailImages) {
        return new ListingContent(
                c.title(),
                c.shortText(),
                c.description(),
                c.badge(),
                c.highlights(),
                c.tags(),
                c.useCases(),
                c.specs(),
                c.customization(),
                c.customOptions(),
                c.packaging(),
                c.moq(),
                c.sample(),
                c.leadTime(),
                c.documents(),
                c.moqQty(),
                ingredients,
                variants,
                detailImages);
    }

    static Data standard() {
        Data d = new Data();
        d.category(1, "gifts", true, true);
        d.status(100, ProductStatus.ACTIVE);
        d.listing(1, "R-1", "pin", 1, "PUBLISHED", List.of(100L));
        d.listing(2, "R-2", "mug", 1, "PUBLISHED", List.of(100L));
        d.kb.add(new PublishedRow(
                "terms", "TERMS", 2, "{\"en\":\"Terms\",\"zh\":\"条款\"}", "{\"en\":\"A\",\"zh\":\"甲\"}"));
        d.kb.add(new PublishedRow("faq-1", "FAQ", 1, "{\"en\":\"Q\",\"zh\":\"问\"}", "{\"en\":\"A\",\"zh\":null}"));
        d.redirects.add(new RedirectRow("/old-pin", "/product-pin"));
        d.redirects.add(new RedirectRow("/old-mug", "/product-mug"));
        return d;
    }

    static final class Data {
        final List<CategoryRow> categories = new ArrayList<>();
        final List<ListingRow> listings = new ArrayList<>();
        final List<ProductRel> rels = new ArrayList<>();
        final List<MediaRow> media = new ArrayList<>();
        final Map<Long, ProductStatus> statuses = new HashMap<>();
        final List<PublishedRow> kb = new ArrayList<>();
        final List<RedirectRow> redirects = new ArrayList<>();

        void category(long id, String slug, boolean enabled, boolean complete) {
            categories.add(new CategoryRow(
                    id,
                    slug,
                    "{\"en\":\"Gifts\",\"zh\":\"礼品\"}",
                    "{\"en\":\"Intro\",\"zh\":\"简介\"}",
                    complete ? "product/2026/11/cover.webp" : null,
                    complete ? "{\"en\":\"Cover\",\"zh\":\"封面\"}" : null,
                    1,
                    enabled,
                    0,
                    LocalDateTime.now()));
        }

        void listing(long id, String ref, String slug, long category, String status, List<Long> products) {
            String json = B2bJson.write(content(bi("Pin", "徽章")));
            json = json.substring(0, json.length() - 1) + ",\"secretExtra\":{\"operator\":1}}";
            listings.add(new ListingRow(
                    id, 7777777L, ref, slug, category, 1, json, status, null, null, 3, LocalDateTime.now()));
            products.forEach(p -> rels.add(new ProductRel(id, p)));
            media.add(new MediaRow(id, 0, "product/2026/11/8888888-" + id + ".jpg", "{\"en\":\"Alt\",\"zh\":\"图\"}"));
        }

        void title(int index, Bilingual title) {
            ListingRow r = listings.get(index);
            listings.set(
                    index,
                    new ListingRow(
                            r.id(),
                            r.familyId(),
                            r.refNo(),
                            r.slug(),
                            r.categoryId(),
                            r.sort(),
                            B2bJson.write(content(title)),
                            r.status(),
                            null,
                            null,
                            r.version(),
                            r.updatedAt()));
        }

        /** 换掉某条展示内容（b2b-#44：可选款式、成分、详情长图）。 */
        void replaceContent(int index, ListingContent c) {
            ListingRow r = listings.get(index);
            listings.set(
                    index,
                    new ListingRow(
                            r.id(),
                            r.familyId(),
                            r.refNo(),
                            r.slug(),
                            r.categoryId(),
                            r.sort(),
                            B2bJson.write(c),
                            r.status(),
                            null,
                            null,
                            r.version(),
                            r.updatedAt()));
        }

        /** 第 index 条：两款（一款有图、条码）、成分、一张详情长图。 */
        void cosmetics(int index) {
            replaceContent(
                    index,
                    withExtras(
                            SnapshotFixtures.content(bi("Pin", "徽章")),
                            bi("Water, Glycerin", "水、甘油"),
                            List.of(
                                    new VariantItem(
                                            100L, bi("Rose", "玫瑰"), "6974823941190", "product/2026/12/rose.png"),
                                    new VariantItem(100L, bi("Plain", "原味"), "", "")),
                            List.of(new MediaItem("product/2026/12/detail-1.png", bi("Detail", "详情")))));
        }

        void status(long productId, ProductStatus s) {
            statuses.put(productId, s);
        }

        SnapshotSource source() {
            return new SnapshotSource(
                    5L, false, categories, listings, rels, Map.copyOf(statuses), media, kb, redirects);
        }
    }
}
