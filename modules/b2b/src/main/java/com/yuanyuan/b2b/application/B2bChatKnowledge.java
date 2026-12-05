package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.b2b.domain.SnapshotModel.Listing;
import com.yuanyuan.chat.api.ChatKnowledgeSource;
import com.yuanyuan.common.crypto.Hashes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Component;

/**
 * AI 接待的知识来源（设计 22-B2B 贸易站 §7.2）：与站点快照同一套判定（{@link SnapshotReader} + {@link SnapshotBuilder}）得到的已发布目录与知识库，
 * 取英文精简字段，按参考编号排序；没有价格、库存、货源。版本 = 内容哈希，缓存 60 秒。
 */
@Component
class B2bChatKnowledge implements ChatKnowledgeSource {

    static final Duration TTL = Duration.ofSeconds(60);

    /** 商品描述给 AI 的上限：规格、起订量、定制另有字段。 */
    private static final int DESCRIPTION_MAX = 400;

    private final SnapshotReader reader;
    private final Clock clock;
    private Knowledge cached;
    private Instant loadedAt = Instant.EPOCH;

    B2bChatKnowledge(SnapshotReader reader, Clock clock) {
        this.reader = reader;
        this.clock = clock;
    }

    @Override
    public synchronized Knowledge load() {
        Instant now = clock.instant();
        if (cached == null || !now.isBefore(loadedAt.plus(TTL))) {
            cached = build(reader.read(), now);
            loadedAt = now;
        }
        return cached;
    }

    static Knowledge build(SnapshotSource source, Instant now) {
        List<Item> items = listings(source, now).stream()
                .sorted(Comparator.comparing(Listing::refNo))
                .map(B2bChatKnowledge::item)
                .toList();
        List<Article> articles = source.kb().stream()
                .map(k -> new Article(
                        k.code(), k.category(), title(B2bJson.read(k.title())), english(B2bJson.read(k.body()))))
                .filter(a -> !a.body().isBlank())
                .sorted(Comparator.comparing(Article::code))
                .toList();
        String version = Hashes.sha256Hex(B2bJson.JSON.writeValueAsString(List.of(items, articles)));
        return new Knowledge(version, items, articles);
    }

    /** 目录发不出去（没有完整类目、没有商品）时只有知识库。 */
    private static List<Listing> listings(SnapshotSource source, Instant now) {
        try {
            SnapshotModel m =
                    SnapshotBuilder.build(source, UnaryOperator.identity(), now).model();
            return m.listings();
        } catch (PublishFailure e) {
            return List.of();
        }
    }

    private static Item item(Listing l) {
        Map<String, String> facts = new TreeMap<>();
        put(facts, "category", l.category());
        put(facts, "summary", english(l.shortText()));
        put(facts, "description", cut(english(l.description())));
        put(facts, "useCases", english(l.useCases()));
        put(facts, "highlights", join(l.highlights().en()));
        put(
                facts,
                "specs",
                join(l.specs().stream()
                        .map(s -> english(s.name()) + ": " + english(s.value()))
                        .filter(s -> !s.startsWith(": ") && !s.endsWith(": "))
                        .toList()));
        put(facts, "customization", english(l.customization()));
        put(facts, "customOptions", join(l.customOptions().en()));
        put(facts, "packaging", join(l.packaging().en()));
        put(facts, "moq", english(l.terms().moq()));
        put(
                facts,
                "moqQty",
                l.terms().moqQty() == null ? "" : l.terms().moqQty().toString());
        put(facts, "sample", english(l.terms().sample()));
        put(facts, "leadTime", english(l.terms().leadTime()));
        put(facts, "documents", english(l.terms().documents()));
        // b2b-#44：可选款式（款名与条码）与成分表（截断）
        put(
                facts,
                "variants",
                l.variants() == null
                        ? ""
                        : join(l.variants().stream()
                                .map(v -> english(v.name()) + (v.code().isEmpty() ? "" : " (barcode " + v.code() + ")"))
                                .toList()));
        put(facts, "ingredients", l.ingredients() == null ? "" : cut(english(l.ingredients())));
        return new Item(l.refNo(), l.slug(), title(l.title()), facts);
    }

    private static void put(Map<String, String> facts, String key, String value) {
        if (value != null && !value.isBlank()) {
            facts.put(key, value.strip());
        }
    }

    private static String join(List<String> values) {
        return String.join("; ", values);
    }

    private static String cut(String v) {
        return v.length() <= DESCRIPTION_MAX ? v : v.substring(0, DESCRIPTION_MAX);
    }

    private static String english(Bilingual b) {
        return b == null || b.en() == null ? "" : b.en().strip();
    }

    private static Map<String, String> title(Bilingual b) {
        Map<String, String> out = new TreeMap<>();
        if (b != null) {
            put(out, "en", b.en());
            put(out, "zh", b.zh());
        }
        return out;
    }
}
