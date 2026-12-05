package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.b2b.domain.SnapshotModel.Image;
import com.yuanyuan.b2b.domain.SnapshotModel.Kb;
import com.yuanyuan.b2b.domain.SnapshotModel.Listing;
import com.yuanyuan.b2b.domain.SnapshotModel.Redirect;
import com.yuanyuan.b2b.domain.SnapshotModel.Spec;
import com.yuanyuan.b2b.domain.SnapshotModel.Terms;
import com.yuanyuan.b2b.infrastructure.CategoryRepository.CategoryRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.MediaRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.product.api.ProductStatus;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * 由数据拼出快照（纯计算）：启用且完整的类目、其下已发布且产品没问题的商品、启用且有已发布版本的知识库、跳转。
 * 列表按 sort 再按 refNo（类目 slug、知识库 code、跳转 from）排，同内容同哈希。只从类型化的内容取字段，
 * content JSON 里多出来的字段不会带出去。
 */
final class SnapshotBuilder {

    private static final DateTimeFormatter VERSION_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private SnapshotBuilder() {}

    /** @param productIds 快照里商品关联的产品（不进对外 JSON，随发布记录存库） */
    record Built(SnapshotModel model, String contentSha256, Set<Long> productIds) {}

    /**
     * @param mediaKey 对象存储 key → 快照里的图片 key（media/{sha256}.{ext}）；读不到或类型不对抛 {@link PublishFailure}
     */
    static Built build(SnapshotSource s, UnaryOperator<String> mediaKey, Instant now) {
        Map<Long, CategoryRow> included = new HashMap<>();
        for (CategoryRow c : s.categories()) {
            if (c.enabled() && complete(c)) {
                included.put(c.id(), c);
            }
        }
        if (included.isEmpty()) {
            throw new PublishFailure(PublishFailCode.EMPTY_CATEGORIES, "", true);
        }
        List<ListingRow> listings = s.listings().stream()
                .filter(l -> ListingStatus.PUBLISHED.name().equals(l.status()))
                .filter(l -> included.containsKey(l.categoryId()))
                .filter(productsOk(s))
                .sorted(Comparator.comparingInt(ListingRow::sort).thenComparing(ListingRow::refNo))
                .toList();
        if (listings.isEmpty()) {
            throw new PublishFailure(PublishFailCode.EMPTY_LISTINGS, "", true);
        }
        Map<Long, List<MediaRow>> media = new HashMap<>();
        s.media()
                .forEach(m -> media.computeIfAbsent(m.listingId(), k -> new ArrayList<>())
                        .add(m));
        SnapshotModel m = new SnapshotModel(
                SnapshotModel.SCHEMA_VERSION,
                "",
                now.truncatedTo(ChronoUnit.SECONDS).toString(),
                included.values().stream()
                        .sorted(Comparator.comparingInt(CategoryRow::sort).thenComparing(CategoryRow::slug))
                        .map(c -> category(c, mediaKey))
                        .toList(),
                listings.stream()
                        .map(l -> listing(
                                l,
                                included.get(l.categoryId()).slug(),
                                media.getOrDefault(l.id(), List.of()),
                                mediaKey))
                        .toList(),
                s.kb().stream()
                        .map(k -> new Kb(
                                k.code(),
                                k.category(),
                                k.sort(),
                                text(B2bJson.read(k.title())),
                                text(B2bJson.read(k.body()))))
                        .sorted(Comparator.comparingInt(Kb::sort).thenComparing(Kb::code))
                        .toList(),
                s.redirects().stream()
                        .map(r -> new Redirect(r.fromPath(), r.toPath()))
                        .sorted(Comparator.comparing(Redirect::from))
                        .toList());
        String hash = SnapshotJson.contentSha256(SnapshotJson.tree(m));
        Set<Long> listingIds = listings.stream().map(ListingRow::id).collect(Collectors.toSet());
        Set<Long> productIds = s.productRels().stream()
                .filter(r -> listingIds.contains(r.listingId()))
                .map(ProductRel::productId)
                .collect(Collectors.toCollection(TreeSet::new));
        return new Built(m.withVersion(VERSION_TIME.format(now) + "-" + hash.substring(0, 8)), hash, productIds);
    }

    /** 至少一个产品、都查得到、没有封禁的；停产（RETIRED）不下架（设计 §4.1）。 */
    private static Predicate<ListingRow> productsOk(SnapshotSource s) {
        Map<Long, List<Long>> products = new HashMap<>();
        for (ProductRel r : s.productRels()) {
            products.computeIfAbsent(r.listingId(), k -> new ArrayList<>()).add(r.productId());
        }
        return l -> {
            List<Long> ids = products.getOrDefault(l.id(), List.of());
            return !ids.isEmpty()
                    && ids.stream().allMatch(id -> s.productStatuses().containsKey(id))
                    && ids.stream().noneMatch(id -> s.productStatuses().get(id) == ProductStatus.BLOCKED);
        };
    }

    private static boolean complete(CategoryRow c) {
        return CategoryRules.complete(
                B2bJson.read(c.name()), B2bJson.read(c.intro()), c.coverKey(), B2bJson.read(c.coverAlt()));
    }

    private static SnapshotModel.Category category(CategoryRow c, UnaryOperator<String> mediaKey) {
        return new SnapshotModel.Category(
                c.slug(),
                c.sort(),
                text(B2bJson.read(c.name())),
                text(B2bJson.read(c.intro())),
                new Image(mediaKey.apply(c.coverKey()), text(B2bJson.read(c.coverAlt()))));
    }

    private static Listing listing(
            ListingRow l, String category, List<MediaRow> media, UnaryOperator<String> mediaKey) {
        ListingContent c = B2bJson.readContent(l.content());
        return new Listing(
                l.refNo(),
                l.slug(),
                category,
                l.sort(),
                c.title(),
                c.shortText(),
                c.description(),
                c.badge(),
                c.highlights(),
                c.tags(),
                c.useCases(),
                c.specs().stream().map(r -> new Spec(r.name(), r.value())).toList(),
                c.customization(),
                c.customOptions(),
                c.packaging(),
                new Terms(c.moq(), c.sample(), c.leadTime(), c.documents(), c.moqQty()),
                media.stream()
                        .sorted(Comparator.comparingInt(MediaRow::sort))
                        .map(m -> new Image(mediaKey.apply(m.objectKey()), text(B2bJson.read(m.alt()))))
                        .toList(),
                c.ingredients().en().isEmpty() && c.ingredients().zh().isEmpty() ? null : c.ingredients(),
                c.variants().isEmpty()
                        ? null
                        : c.variants().stream()
                                .map(v -> new SnapshotModel.Variant(
                                        v.name(),
                                        v.code(),
                                        v.imageKey().isEmpty()
                                                ? null
                                                : new Image(mediaKey.apply(v.imageKey()), v.name())))
                                .toList(),
                c.detailImages().isEmpty()
                        ? null
                        : c.detailImages().stream()
                                .map(m -> new Image(mediaKey.apply(m.objectKey()), m.alt()))
                                .toList());
    }

    private static Bilingual text(Bilingual b) {
        return new Bilingual(b == null || b.en() == null ? "" : b.en(), b == null || b.zh() == null ? "" : b.zh());
    }
}
