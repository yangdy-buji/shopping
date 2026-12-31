package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UndeliverableReason;
import com.yuanyuan.fulfillment.domain.FreightCalculator.ChargeMode;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Item;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Rule;
import com.yuanyuan.fulfillment.domain.FreightCalculator.Template;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FulfillmentDomainTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Rule rule(
            String level,
            String type,
            List<String> codes,
            boolean undeliverable,
            String first,
            String fee,
            String addUnit,
            String addFee,
            int priority) {
        return new Rule(level, type, codes, undeliverable, d(first), d(fee), d(addUnit), d(addFee), priority);
    }

    static final List<Rule> RULES = List.of(
            rule("STANDARD", "STATE", List.of("AK", "HI"), false, "16", "12.99", "16", "2.00", 1),
            rule("STANDARD", "STATE", List.of("AE"), true, "16", "0", "0", "0", 2),
            rule("STANDARD", "ALL", null, false, "16", "5.99", "16", "1.00", 10),
            rule("EXPEDITED", "ALL", null, false, "16", "14.99", "16", "2.00", 10));

    @Test
    void byWeightFirstAndAdditionalSteps() {
        Template t = new Template(1, ChargeMode.BY_WEIGHT, RULES);
        // 2 件 × 12 oz = 24 oz：首重 16 oz + 1 个续重单位
        var r = FreightCalculator.charge(t, "STANDARD", "CA", List.of(new Item(d("2"), d("12"))));
        assertThat(r.deliverable()).isTrue();
        assertThat(r.fee()).isEqualByComparingTo("6.99");
        // 恰好首重内
        assertThat(FreightCalculator.charge(t, "STANDARD", "CA", List.of(new Item(d("1"), d("16"))))
                        .fee())
                .isEqualByComparingTo("5.99");
        // 州规则优先于 ALL；48 oz → 首重 + 2 个续重
        assertThat(FreightCalculator.charge(t, "STANDARD", "HI", List.of(new Item(d("3"), d("16"))))
                        .fee())
                .isEqualByComparingTo("16.99");
        // 重量未知按 0
        assertThat(FreightCalculator.charge(t, "STANDARD", "CA", List.of(new Item(d("1"), null)))
                        .fee())
                .isEqualByComparingTo("5.99");
    }

    @Test
    void undeliverableRegionAndMissingServiceLevel() {
        Template t = new Template(1, ChargeMode.BY_WEIGHT, RULES);
        var ae = FreightCalculator.charge(t, "STANDARD", "AE", List.of(new Item(d("1"), d("1"))));
        assertThat(ae.deliverable()).isFalse();
        // 原因码 + 资源 key；英文渲染与迁移前的自由文案逐字一致（提示文案 I18N 第二阶段 Y 组）
        assertThat(ae.reason()).isEqualTo(UndeliverableReason.REGION_RESTRICTED);
        assertThat(ae.reasonText().key()).isEqualTo("price.warning.UNDELIVERABLE.region");
        assertThat(DefaultMessages.find(ae.reasonText())).hasValue("This item can't be shipped to AE.");
        Template noExpedited = new Template(2, ChargeMode.FIXED, List.of(RULES.get(2)));
        var missing = FreightCalculator.charge(noExpedited, "EXPEDITED", "CA", List.of(new Item(d("1"), d("1"))));
        assertThat(missing.deliverable()).isFalse();
        assertThat(missing.reason()).isEqualTo(UndeliverableReason.SERVICE_LEVEL_UNAVAILABLE);
        assertThat(DefaultMessages.find(missing.reasonText()))
                .hasValue("Shipping option expedited isn't available for this address.");
        assertThat(DefaultMessages.find(UndeliverableReason.REGION_RESTRICTED.text(null)))
                .hasValue("This item can't be shipped to this address.");
        assertThat(DefaultMessages.find(UndeliverableReason.NO_FREIGHT_TEMPLATE.text(null)))
                .hasValue("Shipping is not configured for this seller.");
        assertThat(FreightCalculator.charge(noExpedited, "STANDARD", null, List.of(new Item(d("5"), d("99"))))
                        .fee())
                .isEqualByComparingTo("5.99");
    }

    /** 中国站按省份（C3-3c，cn-#35）：PROVINCE 规则按区划代码前两位匹配，先于 STATE 与 ALL；偏远省份加价或不配送。 */
    @Test
    void provinceRulesMatchRegionCodePrefix() {
        Template t = new Template(
                4,
                ChargeMode.BY_WEIGHT,
                List.of(
                        rule("STANDARD", "PROVINCE", List.of("65", "63"), false, "16", "18.00", "16", "6.00", 1),
                        rule("STANDARD", "PROVINCE", List.of("54"), true, "16", "0", "0", "0", 2),
                        rule("STANDARD", "ALL", null, false, "16", "8.00", "16", "2.00", 10)));
        // 新疆乌鲁木齐天山区 650102：偏远加价，32 oz = 首重 + 1 个续重
        assertThat(FreightCalculator.charge(t, "STANDARD", "新疆维吾尔自治区", "650102", List.of(new Item(d("2"), d("16"))))
                        .fee())
                .isEqualByComparingTo("24.00");
        // 西藏拉萨城关区 540102：不配送，文案带省份名
        var tibet = FreightCalculator.charge(t, "STANDARD", "西藏自治区", "540102", List.of(new Item(d("1"), d("1"))));
        assertThat(tibet.deliverable()).isFalse();
        assertThat(tibet.reason()).isEqualTo(UndeliverableReason.REGION_RESTRICTED);
        // 浙江杭州西湖区 330106：落到 ALL
        assertThat(FreightCalculator.charge(t, "STANDARD", "浙江省", "330106", List.of(new Item(d("1"), d("16"))))
                        .fee())
                .isEqualByComparingTo("8.00");
        // 没有区划代码（美国站）或代码不合法：PROVINCE 规则不参与
        assertThat(FreightCalculator.charge(t, "STANDARD", "CA", List.of(new Item(d("1"), d("16"))))
                        .fee())
                .isEqualByComparingTo("8.00");
        assertThat(FreightCalculator.charge(t, "STANDARD", null, "65", List.of(new Item(d("1"), d("16"))))
                        .fee())
                .isEqualByComparingTo("8.00");
    }

    @Test
    void byQuantity() {
        Template t = new Template(
                3, ChargeMode.BY_QUANTITY, List.of(rule("STANDARD", "ALL", null, false, "1", "4.00", "2", "1.50", 1)));
        // 4 件：首件 + ceil(3/2)=2 个续件单位
        assertThat(FreightCalculator.charge(t, "STANDARD", "NY", List.of(new Item(d("4"), null)))
                        .fee())
                .isEqualByComparingTo("7.00");
    }

    static final Set<LocalDate> HOLIDAYS = Set.of(LocalDate.of(2026, 11, 26));
    static final ZoneId LA = ZoneId.of("America/Los_Angeles");

    @Test
    void beforeCutoffStartsTodayAndAddsHandlingAndTransitBusinessDays() {
        // 2026-11-23（周一）10:00 PT，截单 14:00，备货 1 天 → 周二发货；时效 2–3 个工作日，跳过感恩节（周四）
        Instant order = LocalDate.of(2026, 11, 23).atTime(10, 0).atZone(LA).toInstant();
        var e = DeliveryCalendar.estimate(order, LA, LocalTime.of(14, 0), 1, 2, 3, HOLIDAYS);
        assertThat(e.beforeCutoff()).isTrue();
        assertThat(e.shipBy()).isEqualTo(LocalDate.of(2026, 11, 24));
        assertThat(e.earliest()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(e.latest()).isEqualTo(LocalDate.of(2026, 11, 30));
    }

    @Test
    void officialPromiseWindowWithDefaultWarehouseAndPublishedTransit() {
        // 官网口径（iteration-5 #663、#678）：1–3 个工作日发出，Standard 3–7、Expedited 2–3 个工作日；
        // 默认仓备货 1 天、截单 14:00 + 时效表（V202612226602）→ 发货与送达都落在官网区间内
        // 2026-12-07（周一）10:00 PT 截单前：周二发（+1），Standard 周五 – 下周四（+4 至 +8 个工作日）
        Instant before = LocalDate.of(2026, 12, 7).atTime(10, 0).atZone(LA).toInstant();
        var std = DeliveryCalendar.estimate(before, LA, LocalTime.of(14, 0), 1, 3, 7, Set.of());
        assertThat(std.shipBy()).isEqualTo(LocalDate.of(2026, 12, 8));
        assertThat(std.earliest()).isEqualTo(LocalDate.of(2026, 12, 11));
        assertThat(std.latest()).isEqualTo(LocalDate.of(2026, 12, 17));
        var exp = DeliveryCalendar.estimate(before, LA, LocalTime.of(14, 0), 1, 2, 3, Set.of());
        assertThat(exp.earliest()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(exp.latest()).isEqualTo(LocalDate.of(2026, 12, 11));
        // 15:00 截单后：周三发（+2），Standard 下周一 – 下周五（+5 至 +9），仍不晚于官网上限 +10
        Instant after = LocalDate.of(2026, 12, 7).atTime(15, 0).atZone(LA).toInstant();
        var late = DeliveryCalendar.estimate(after, LA, LocalTime.of(14, 0), 1, 3, 7, Set.of());
        assertThat(late.shipBy()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(late.earliest()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(late.latest()).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    void afterCutoffAndWeekendRollForward() {
        // 周五 15:00 截单后 → 顺延到周六 → 滚到周一起算，备货 0 天当天发
        Instant order = LocalDate.of(2026, 11, 20).atTime(15, 0).atZone(LA).toInstant();
        var e = DeliveryCalendar.estimate(order, LA, LocalTime.of(14, 0), 0, 1, 2, Set.of());
        assertThat(e.beforeCutoff()).isFalse();
        assertThat(e.shipBy()).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(e.latest()).isEqualTo(LocalDate.of(2026, 11, 25));
        assertThat(DeliveryCalendar.isBusinessDay(LocalDate.of(2026, 11, 26), HOLIDAYS))
                .isFalse();
    }

    /** 中国站（cn-#99、cn-#166）：备货与在途都按自然日，发货日不晚于下单后 48 小时。 */
    @Test
    void chinaShipsOnWeekendsAndWithinTheHourLimit() {
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        // 2026-12-25（周五）截单前，备货 1 天 → 周六发货；在途 2–5 个自然日
        Instant friday =
                LocalDate.of(2026, 12, 25).atTime(10, 0).atZone(shanghai).toInstant();
        var e = DeliveryCalendar.estimateCalendarTransit(friday, shanghai, LocalTime.of(16, 0), 1, 2, 5, 48);
        assertThat(e.beforeCutoff()).isTrue();
        assertThat(e.shipBy()).isEqualTo(LocalDate.of(2026, 12, 26));
        assertThat(e.earliest()).isEqualTo(LocalDate.of(2026, 12, 28));
        assertThat(e.latest()).isEqualTo(LocalDate.of(2026, 12, 31));
        // 截单后、备货配了 5 天：仍不晚于 48 小时所在的周日
        Instant evening =
                LocalDate.of(2026, 12, 25).atTime(20, 0).atZone(shanghai).toInstant();
        var late = DeliveryCalendar.estimateCalendarTransit(evening, shanghai, LocalTime.of(16, 0), 5, 2, 5, 48);
        assertThat(late.beforeCutoff()).isFalse();
        assertThat(late.shipBy()).isEqualTo(LocalDate.of(2026, 12, 27));
    }
}
