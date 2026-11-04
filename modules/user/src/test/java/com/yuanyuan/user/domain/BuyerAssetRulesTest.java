package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.BuyerAssetApi.ViewedProduct;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.StockAlertStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BuyerAssetRulesTest {

    static final Instant NOW = Instant.parse("2026-11-04T12:00:00Z");

    @Test
    void viewsAreRecordedUnlessAnalyticsWasRefused() {
        assertThat(BuyerAssetRules.viewsAllowed(null)).as("未决定").isTrue();
        assertThat(BuyerAssetRules.viewsAllowed(ConsentStatus.GRANTED)).isTrue();
        assertThat(BuyerAssetRules.viewsAllowed(ConsentStatus.DENIED)).isFalse();
        assertThat(BuyerAssetRules.viewsAllowed(ConsentStatus.WITHDRAWN)).isFalse();
    }

    @Test
    void waitingPastExpiryCountsAsExpired() {
        assertThat(BuyerAssetRules.effectiveStatus(StockAlertStatus.WAITING, NOW, NOW))
                .isEqualTo(StockAlertStatus.EXPIRED);
        assertThat(BuyerAssetRules.effectiveStatus(StockAlertStatus.WAITING, NOW.plusSeconds(1), NOW))
                .isEqualTo(StockAlertStatus.WAITING);
        assertThat(BuyerAssetRules.effectiveStatus(StockAlertStatus.NOTIFIED, NOW.minusSeconds(1), NOW))
                .isEqualTo(StockAlertStatus.NOTIFIED);
    }

    @Test
    void mergeDistrustsTheBrowser() {
        List<ViewedProduct> clean = BuyerAssetRules.sanitizeMerge(
                java.util.Arrays.asList(
                        new ViewedProduct(1, NOW.minus(Duration.ofDays(1))),
                        new ViewedProduct(1, NOW.minus(Duration.ofDays(2))),
                        new ViewedProduct(2, NOW.plus(Duration.ofDays(30))),
                        new ViewedProduct(3, NOW.minus(Duration.ofDays(91))),
                        new ViewedProduct(-4, NOW),
                        new ViewedProduct(5, null),
                        null),
                NOW);
        assertThat(clean)
                .containsExactly(new ViewedProduct(2, NOW), new ViewedProduct(1, NOW.minus(Duration.ofDays(1))));
        assertThat(BuyerAssetRules.sanitizeMerge(null, NOW)).isEmpty();
    }

    @Test
    void mergeKeepsTheNewestWithinTheLimit() {
        List<ViewedProduct> many = new ArrayList<>();
        for (int i = 1; i <= BuyerAssetRules.MAX_MERGE + 10; i++) {
            many.add(new ViewedProduct(i, NOW.minusSeconds(i)));
        }
        List<ViewedProduct> clean = BuyerAssetRules.sanitizeMerge(many, NOW);
        assertThat(clean).hasSize(BuyerAssetRules.MAX_MERGE);
        assertThat(clean.getFirst().productId()).isEqualTo(1);
        assertThat(clean.getLast().productId()).isEqualTo(BuyerAssetRules.MAX_MERGE);
    }
}
