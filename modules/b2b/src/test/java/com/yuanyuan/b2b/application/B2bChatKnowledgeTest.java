package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.application.SnapshotFixtures.Data;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Article;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Item;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.product.api.ProductStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class B2bChatKnowledgeTest {

    private static final Instant NOW = Instant.parse("2026-11-24T15:30:00Z");

    @Test
    void onlyWhatTheSiteShowsInEnglishSortedByRef() {
        Data d = SnapshotFixtures.standard();
        Collections.reverse(d.listings);
        d.listing(10, "R-10", "draft", 1, "DRAFT", List.of(100L));
        d.status(200, ProductStatus.BLOCKED);
        d.listing(14, "R-14", "has-blocked", 1, "PUBLISHED", List.of(200L));
        Knowledge k = build(d);
        assertThat(k.items()).extracting(Item::refNo).containsExactly("R-1", "R-2");
        Item pin = k.items().getFirst();
        assertThat(pin.title()).containsEntry("en", "Pin").containsEntry("zh", "徽章");
        assertThat(pin.facts())
                .containsEntry("summary", "Short")
                .containsEntry("specs", "Material: Iron")
                .containsEntry("packaging", "Opp bag")
                .doesNotContainKeys("moq", "moqQty", "leadTime");
        assertThat(k.articles()).extracting(Article::code).containsExactly("faq-1", "terms");
        assertThat(k.toString())
                .doesNotContainIgnoringCase("price")
                .doesNotContain("7777777", "secretExtra", "cover.webp", "任意造型");
    }

    @Test
    void variantsAndIngredientsInEnglishWithoutImagesOrProductIds() {
        Data d = SnapshotFixtures.standard();
        d.cosmetics(0);
        Item pin = build(d).items().getFirst();
        assertThat(pin.facts())
                .containsEntry("variants", "Rose (barcode 6974823941190); Plain")
                .containsEntry("ingredients", "Water, Glycerin");
        assertThat(build(d).toString()).doesNotContain("rose.png", "detail-1.png", "玫瑰");
    }

    @Test
    void theVersionFollowsTheContent() {
        Data same = SnapshotFixtures.standard();
        Collections.reverse(same.listings);
        Collections.reverse(same.kb);
        assertThat(build(same).version())
                .isEqualTo(build(SnapshotFixtures.standard()).version());
        Data changed = SnapshotFixtures.standard();
        changed.title(0, SnapshotFixtures.bi("Pin!", "徽章"));
        assertThat(build(changed).version())
                .isNotEqualTo(build(SnapshotFixtures.standard()).version());
    }

    @Test
    void withoutACatalogOnlyTheArticlesRemain() {
        Data d = SnapshotFixtures.standard();
        d.categories.clear();
        assertThat(build(d).items()).isEmpty();
        assertThat(build(d).articles()).hasSize(2);
    }

    @Test
    void cachedForAMinute() {
        SnapshotReader reader = mock(SnapshotReader.class);
        when(reader.read()).thenReturn(SnapshotFixtures.standard().source());
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        B2bChatKnowledge k = new B2bChatKnowledge(reader, new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        });
        k.load();
        now.set(NOW.plus(Duration.ofSeconds(59)));
        k.load();
        verify(reader, times(1)).read();
        now.set(NOW.plus(Duration.ofSeconds(60)));
        k.load();
        verify(reader, times(2)).read();
    }

    private static Knowledge build(Data d) {
        return B2bChatKnowledge.build(d.source(), NOW);
    }
}
