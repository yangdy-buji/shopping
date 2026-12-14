package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingTextLimits;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetProduct;
import com.yuanyuan.b2b.api.VariantItem;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.ListingPublishPolicy;
import com.yuanyuan.b2b.domain.ReservedSlugs;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.domain.SnapshotRules;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 规格表一个系列的校验与展示内容整理，不写库。 */
@Component
class SpecSheetContents {

    static final int MAX_REF = 32;
    static final int MAX_SLUG = 80;
    private static final Pattern PRODUCT_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,39}");

    private final B2bSettings settings;

    SpecSheetContents(B2bSettings settings) {
        this.settings = settings;
    }

    /** 一个系列整理好的内容：可选款式按 products 顺序，产品 id 待回填。 */
    record Prepared(String slug, ListingContent content, List<MediaItem> media, List<SheetProduct> products) {}

    /** 只读结构化字段；不合格返回 null（已记待补）。 */
    Prepared prepare(SpecSheetRun run, SheetListing l, String ref) {
        Head head = head(run, l, ref);
        if (head == null) {
            return null;
        }
        String slug = head.slug();
        ListingContent c = head.content();
        List<SheetProduct> products = products(run, l, ref);
        if (products == null) {
            return null;
        }
        List<MediaItem> media = images(run, ref, l.media(), ListingPublishPolicy.MAX_IMAGES, c.title(), null);
        List<MediaItem> details =
                images(run, ref, l.detailImages(), ListingTextLimits.DETAIL_IMAGES, c.title(), "detail");
        if (media == null || details == null) {
            return null;
        }
        ListingContent content = content(c, products, details);
        flagContent(run, ref, c, content, media);
        return new Prepared(slug, content, media, products);
    }

    /** 系列头部校验通过后的 slug 与原始展示内容。 */
    private record Head(String slug, ListingContent content) {}

    /** 校验参考编号、slug（含站点占用与旧跳转占用）、英文标题与款名；不合格记待补并返回 null。 */
    private static Head head(SpecSheetRun run, SheetListing l, String ref) {
        if (ref.isEmpty() || ref.length() > MAX_REF) {
            run.todo(ref, "ref", "REF_INVALID", String.valueOf(MAX_REF));
            return null;
        }
        String slug = ImportTexts.strip(l.slug());
        if (!SlugRules.isValid(slug, MAX_SLUG) || SnapshotRules.RESERVED_LISTING_SLUGS.contains(slug)) {
            run.todo(ref, "slug", "SLUG_INVALID", slug, String.valueOf(MAX_SLUG));
            return null;
        }
        if (ReservedSlugs.redirected(slug)) {
            run.todo(ref, "slug", "SLUG_RESERVED", slug);
            return null;
        }
        ListingContent c = l.content();
        if (c == null || ImportTexts.blank(c.title().en()) || c.title().en().length() > ImportTexts.MAX_TEXT) {
            run.todo(ref, "title", "TITLE_INVALID", String.valueOf(ImportTexts.MAX_TEXT));
            return null;
        }
        if (ImportTexts.blank(l.familyNameEn()) || l.familyNameEn().strip().length() > ImportTexts.MAX_TEXT) {
            run.todo(ref, "family", "FAMILY_NAME_INVALID", String.valueOf(ImportTexts.MAX_TEXT));
            return null;
        }
        return new Head(slug, c);
    }

    /** 校验变体产品：个数、导入键（格式与整批不重复）、款式名、款式图、交易信息；缺条码只记待补。不合格返回 null。 */
    private static List<SheetProduct> products(SpecSheetRun run, SheetListing l, String ref) {
        List<SheetProduct> products = ImportTexts.list(l.products());
        if (products.isEmpty() || products.size() > ListingTextLimits.VARIANTS) {
            run.todo(ref, "products", "PRODUCTS_COUNT", String.valueOf(ListingTextLimits.VARIANTS));
            return null;
        }
        Set<String> names = new HashSet<>();
        for (SheetProduct p : products) {
            if (p.key() == null || !PRODUCT_KEY.matcher(p.key().strip()).matches()) {
                run.todo(ref, "products", "PRODUCT_KEY_INVALID", ImportTexts.nz(p.key()));
                return null;
            }
            if (!run.seenKeys.add(p.key().strip())) {
                run.todo(ref, "products", "PRODUCT_KEY_DUPLICATE", p.key());
                return null;
            }
            Bilingual n = ImportTexts.trim(p.variantName());
            if (!n.complete() || !names.add(n.en().toLowerCase(Locale.ROOT))) {
                run.todo(ref, "variants", "VARIANT_NAME_INVALID", p.key());
                return null;
            }
            if (p.image() != null && !ImportRecords.validImage(p.image())) {
                run.todo(ref, "images", "IMAGE_KEY_INVALID", p.key());
                return null;
            }
            if (p.trade() == null) {
                run.todo(ref, "trade", "TRADE_MISSING", p.key());
                return null;
            }
            if (ImportTexts.blank(p.gtin())) {
                run.todo(ref, "gtin", "GTIN_MISSING", p.key());
            }
        }
        return products;
    }

    /** 整理展示内容：款式按 products 顺序（产品 id 待回填），详情图替换原来的。 */
    private static ListingContent content(ListingContent c, List<SheetProduct> products, List<MediaItem> details) {
        List<VariantItem> variants = products.stream()
                .map(p -> new VariantItem(
                        null,
                        ImportTexts.trim(p.variantName()),
                        ImportTexts.nz(p.gtin()).strip(),
                        p.image() == null ? "" : p.image().key()))
                .toList();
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
                c.ingredients(),
                variants,
                details);
    }

    /** 不拦导入、只记待补的问题：三项文案不全、命中违禁词、没有展示图。 */
    private void flagContent(
            SpecSheetRun run, String ref, ListingContent c, ListingContent content, List<MediaItem> media) {
        if (!c.title().complete()
                || !c.shortText().complete()
                || !c.description().complete()) {
            run.todo(ref, "content", "CONTENT_INCOMPLETE");
        }
        List<String> hits = BlockedTerms.hits(settings.blockedTerms(), ListingPublishPolicy.texts(content, media));
        if (!hits.isEmpty()) {
            run.todo(ref, "content", "CONTENT_BLOCKED", String.join(", ", hits));
        }
        if (media.isEmpty()) {
            run.todo(ref, "images", "NO_IMAGES");
        }
    }

    /** 图片：替代文本 = 标题（详情图加“详情图 n”）。 */
    List<MediaItem> images(SpecSheetRun run, String ref, List<ImportImage> in, int max, Bilingual title, String kind) {
        List<ImportImage> imgs = ImportTexts.list(in);
        if (imgs.size() > max) {
            run.todo(ref, "images", "IMAGES_TOO_MANY", String.valueOf(max));
            return null;
        }
        List<MediaItem> out = new ArrayList<>();
        int n = 0;
        for (ImportImage i : imgs) {
            n++;
            if (!ImportRecords.validImage(i)) {
                run.todo(ref, "images", "IMAGE_KEY_INVALID", String.valueOf(n));
                return null;
            }
            Bilingual alt = kind == null
                    ? new Bilingual(ImportTexts.cut(title.en()), ImportTexts.cut(title.zh()))
                    : new Bilingual(
                            ImportTexts.cut(title.en() + " – detail " + n), ImportTexts.cut(title.zh() + " 详情图 " + n));
            out.add(new MediaItem(i.key(), alt));
        }
        return out;
    }
}
