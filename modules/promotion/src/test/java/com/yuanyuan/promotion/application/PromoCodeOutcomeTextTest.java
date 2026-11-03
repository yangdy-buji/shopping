package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 优惠码校验结果改为原因码 + 文案 key（提示文案 I18N 第二阶段 · 交易，iteration-4 #292）：英文与迁移前的字面量逐字一致，
 * 结果记录同时带原因码、key 与英文兜底。
 */
class PromoCodeOutcomeTextTest {

    private final PromoCodeService service = new PromoCodeService(
            mock(PromoCodeMapper.class),
            mock(CouponTemplateMapper.class),
            mock(PromotionCatalog.class),
            mock(NewBuyers.class),
            mock(StringRedisTemplate.class));

    @Test
    void reasonKeysRenderTheOriginalEnglish() {
        Map<MessageText, String> cases = new LinkedHashMap<>();
        cases.put(
                MessageText.of(PromotionError.PROMO_CODE_INVALID), PromotionError.PROMO_CODE_INVALID.defaultMessage());
        cases.put(
                MessageText.of(PromotionError.PROMO_CODE_CHALLENGE_REQUIRED),
                PromotionError.PROMO_CODE_CHALLENGE_REQUIRED.defaultMessage());
        cases.put(
                MessageText.variant(PromotionError.PROMO_CODE_INVALID, "fullyRedeemed"),
                "This promo code has been fully redeemed.");
        cases.put(MessageText.variant(PromotionError.PROMO_CODE_INVALID, "expired"), "This promo code has expired.");
        cases.put(
                MessageText.variant(PromotionError.PROMO_CODE_INVALID, "newCustomersOnly"),
                "This promo code is for new customers only.");
        cases.put(
                MessageText.variant(PromotionError.PROMO_CODE_INVALID, "alreadyUsed"),
                "You have already used this promo code.");
        for (String name : new String[] {"Spring Sale", "Joe's {VIP} 10% off", "null"}) {
            cases.put(MessageText.of("promo.code.APPLIED", name), "Code applied: " + name);
        }
        cases.forEach((text, original) ->
                assertThat(DefaultMessages.find(text)).as(text.key()).contains(original));
        String nullName = null;
        assertThat(DefaultMessages.find(MessageText.of("promo.code.APPLIED", String.valueOf(nullName))))
                .contains("Code applied: " + nullName);
    }

    @Test
    void problemsCarryReasonCodeAndKey() {
        PromoCodeService.Problem missing = service.problem(null, 1L, Instant.EPOCH);
        assertThat(missing.reason()).isEqualTo("INVALID");
        assertThat(missing.text().key()).isEqualTo("PROMO_CODE_INVALID");

        PromoCodeRow exhausted = new PromoCodeRow();
        exhausted.status = "EXHAUSTED";
        PromoCodeService.Problem full = service.problem(exhausted, 1L, Instant.EPOCH);
        assertThat(full.reason()).isEqualTo("FULLY_REDEEMED");
        assertThat(full.text().key()).isEqualTo("PROMO_CODE_INVALID.fullyRedeemed");

        PromoCodeOutcome o = PromoCodeOutcome.of("SAVE10", false, full.reason(), full.text());
        assertThat(o.message()).isEqualTo("This promo code has been fully redeemed.");
        assertThat(o.messageKey()).isEqualTo("PROMO_CODE_INVALID.fullyRedeemed");
        assertThat(o.text()).isEqualTo(full.text());
        assertThat(new PromoCodeOutcome("X", false, "Legacy.").text()).isNull();
    }
}
