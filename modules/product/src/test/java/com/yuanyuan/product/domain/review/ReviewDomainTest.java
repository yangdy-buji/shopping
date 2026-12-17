package com.yuanyuan.product.domain.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.domain.review.ReviewAutoModerator.Result;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewDomainTest {

    @Test
    void cleanReviewPasses() {
        var o = ReviewAutoModerator.moderate("Comfortable keys, battery lasts two weeks. Would buy again.", List.of());
        assertThat(o.result()).isEqualTo(Result.PASS);
        assertThat(o.ruleCodes()).isEmpty();
    }

    @Test
    void personalInfoLinksAndProfanityGoToManualQueue() {
        assertThat(ReviewAutoModerator.moderate("Call me at (415) 555-0134", List.of())
                        .ruleCodes())
                .containsExactly(ReviewAutoModerator.PII);
        assertThat(ReviewAutoModerator.moderate("mail jane.doe@example.com", List.of())
                        .ruleCodes())
                .contains(ReviewAutoModerator.PII);
        assertThat(ReviewAutoModerator.moderate("Ship to 1200 Main Street please", List.of())
                        .ruleCodes())
                .containsExactly(ReviewAutoModerator.PII);
        assertThat(ReviewAutoModerator.moderate("cheaper at www.other-shop.com", List.of())
                        .ruleCodes())
                .contains(ReviewAutoModerator.LINK_AD);
        assertThat(ReviewAutoModerator.moderate("use code SAVE20 for discount code", List.of())
                        .ruleCodes())
                .contains(ReviewAutoModerator.LINK_AD);
        assertThat(ReviewAutoModerator.moderate("This is shit.", List.of()).ruleCodes())
                .containsExactly(ReviewAutoModerator.PROFANITY);
        assertThat(ReviewAutoModerator.moderate("Shiitake flavor is great", List.of())
                        .result())
                .isEqualTo(Result.PASS);
        assertThat(ReviewAutoModerator.moderate("terrible widgetco product", List.of("widgetco"))
                        .ruleCodes())
                .containsExactly(ReviewAutoModerator.PROFANITY);
        assertThat(ReviewAutoModerator.moderate("!!!!!!!!!!!!!!", List.of()).ruleCodes())
                .contains(ReviewAutoModerator.OFF_TOPIC);
        assertThat(ReviewAutoModerator.moderate("12 oz bottle, 3 pack works fine", List.of())
                        .result())
                .isEqualTo(Result.PASS);
    }

    @Test
    void moderationIgnoresStarRating() {
        // 结构保证：自动审核的唯一入口不接收星级参数（FTC 16 CFR 465：审核标准与星级无关）
        Method[] methods = Arrays.stream(ReviewAutoModerator.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("moderate"))
                .toArray(Method[]::new);
        assertThat(methods).hasSize(1);
        assertThat(methods[0].getParameterTypes()).doesNotContain(int.class, Integer.class);
        // 同样内容的 1 星与 5 星评价，结果相同（内容相同 → 结果相同）
        String negative = "Broke after two days, very disappointed. Do not buy.";
        assertThat(ReviewAutoModerator.moderate(negative, List.of()).result()).isEqualTo(Result.PASS);
    }

    @Test
    void averageIsRoundedHalfUpToOneDecimal() {
        assertThat(ReviewRules.average(0, 0)).isNull();
        assertThat(ReviewRules.average(9, 2)).isEqualByComparingTo(new BigDecimal("4.5"));
        assertThat(ReviewRules.average(13, 3)).isEqualByComparingTo(new BigDecimal("4.3"));
        assertThat(ReviewRules.average(29, 6)).isEqualByComparingTo(new BigDecimal("4.8"));
        assertThat(ReviewRules.average(25, 6)).isEqualByComparingTo(new BigDecimal("4.2"));
        assertThat(ReviewRules.average(5, 1).scale()).isEqualTo(1);
    }

    @Test
    void nicknamesAreMasked() {
        assertThat(ReviewRules.maskNickname(null)).isEqualTo("Customer");
        assertThat(ReviewRules.maskNickname("  ")).isEqualTo("Customer");
        assertThat(ReviewRules.maskNickname("Jonathan Smith")).isEqualTo("J***n");
        assertThat(ReviewRules.maskNickname("Al")).isEqualTo("A***");
        assertThat(ReviewRules.maskNickname("jane@example.com")).isEqualTo("Customer");
        assertThat(ReviewRules.maskNickname("415 555 0134")).isEqualTo("Customer");
        assertThat(ReviewRules.displayName("Customer", true)).isEqualTo("匿名用户");
        assertThat(ReviewRules.displayName(null, false)).isEqualTo("Customer");
        assertThat(ReviewRules.displayName("J***n", true)).isEqualTo("J***n");
    }

    @Test
    void uploadKeysMustBelongToTheBuyer() {
        String id = "rvu_" + "a".repeat(32);
        assertThat(ReviewRules.ownsUploadKey(7, ReviewRules.uploadKey(7, id))).isTrue();
        assertThat(ReviewRules.ownsUploadKey(8, ReviewRules.uploadKey(7, id))).isFalse();
        assertThat(ReviewRules.ownsUploadKey(7, "review-upload/7/../8/" + id)).isFalse();
        assertThat(ReviewRules.ownsUploadKey(7, "product/x.jpg")).isFalse();
        assertThat(ReviewRules.ownsUploadKey(7, null)).isFalse();
    }

    @Test
    void contentAndRatingAndWindow() {
        assertThat(ReviewRules.normalizeContent("  ok  ", 10)).isEqualTo("ok");
        assertThat(ReviewRules.normalizeContent("   ", 10)).isNull();
        assertThat(ReviewRules.normalizeContent("x".repeat(11), 10)).isNull();
        assertThat(ReviewRules.validRating(0)).isFalse();
        assertThat(ReviewRules.validRating(5)).isTrue();
        Instant now = Instant.parse("2026-11-03T00:00:00Z");
        assertThat(ReviewRules.open("OPEN", now.plusSeconds(1), now)).isTrue();
        assertThat(ReviewRules.open("OPEN", now, now)).isFalse();
        assertThat(ReviewRules.open("EXPIRED", now.plusSeconds(60), now)).isFalse();
    }
}
