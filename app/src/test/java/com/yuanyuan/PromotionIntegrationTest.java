package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.promotion.BudgetAlert;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.events.promotion.CouponReturned;
import com.yuanyuan.events.promotion.PromotionChanged;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.promotion.api.AudienceRule;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightGroup;
import com.yuanyuan.promotion.api.PromotionCalcApi.LockCommand;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionQueryApi;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.ValidityType;
import com.yuanyuan.user.api.CustomerLifecycleApi;
import com.yuanyuan.user.api.CustomerStage;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 迭代 3 切片 2 营销（MySQL + Redis，真实实现）：领券（幂等、每人限领）→ 满减 + 券试算与锁定（行级分摊、尾差）→ 核销 → 部分退款记分摊、
 * 整单全额退款返还券；关单释放（券、预算回减、墓碑）；预算并发（条件更新不超发、80% 告警）；优惠码（通用码校验、提交时兑换、关单作废与回减；
 * 一次性码批次、我的券兑换）；包邮与运费券；赔付券幂等与作废；单张补发；付款时按支付方式身份复核；新客券与生命周期（OrderPaid → ACTIVE）。
 * 每个场景用不同的 sellerId 隔离活动与券。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PromotionIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        PromoEvents promoEvents() {
            return new PromoEvents();
        }
    }

    static class PromoEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(BudgetAlert e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(CouponIssued e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(CouponReturned e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(PromotionChanged e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    static final ScopeRule ALL = new ScopeRule(null, null, null, null, null, null, null, null, null, false, true);
    static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 1_000_000);

    @Autowired
    PromotionCalcApi calc;

    @Autowired
    PromotionAdminApi admin;

    @Autowired
    BuyerCouponApi buyers;

    @Autowired
    PromotionQueryApi query;

    @Autowired
    CustomerLifecycleApi lifecycle;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PromoEvents events;

    // ---------------------------------------------------------------- 工具

    static long next() {
        return 9_000_000L + SEQ.incrementAndGet();
    }

    static QuoteLine line(String key, long seller, String amount, int qty) {
        return new QuoteLine(
                key,
                seller,
                null,
                1000L + key.hashCode() % 100,
                77L,
                null,
                LineType.GOODS,
                null,
                FulfillmentType.PHYSICAL,
                false,
                false,
                Quantity.of(qty),
                Money.usd(amount),
                Set.of());
    }

    static QuoteRequest request(
            QuoteMode mode,
            long buyer,
            List<QuoteLine> lines,
            List<FreightGroup> freights,
            PromotionCalcApi.Selection sel,
            String code) {
        return new QuoteRequest(
                mode,
                buyer,
                "USD",
                Instant.now(),
                lines,
                freights,
                sel,
                code,
                null,
                new PromotionCalcApi.ClientContext("dev-" + buyer, "10.0.0.1"),
                Set.of());
    }

    long thresholdPromotion(long seller, String threshold, String discount, String budget) {
        long id = admin.savePromotion(new PromotionAdminApi.PromotionUpsertCommand(
                UUID.randomUUID().toString(),
                null,
                seller,
                PromotionType.ORDER_THRESHOLD,
                "Save " + discount,
                ALL,
                new ThresholdRules(List.of(new Tier(Money.usd(threshold), Money.usd(discount)))),
                null,
                null,
                true,
                false,
                null,
                "v1",
                Instant.now().minusSeconds(60),
                null,
                Money.usd(budget),
                Bearer.PLATFORM,
                1L));
        admin.changePromotionStatus(seller, id, PromotionStatus.ACTIVE, 1L);
        return id;
    }

    long template(long seller, CouponType type, String face, Distribution d, int perUser, AudienceRule audience) {
        long id = admin.saveTemplate(new PromotionAdminApi.CouponTemplateUpsertCommand(
                UUID.randomUUID().toString(),
                null,
                seller,
                type + " " + seller,
                type,
                CouponPurpose.MARKETING,
                face == null ? null : Money.usd(face),
                type == CouponType.PERCENT_OFF ? new BigDecimal("10") : null,
                null,
                Money.zero(),
                ALL,
                new CouponValidity(ValidityType.RELATIVE, null, null, 30),
                null,
                perUser,
                d,
                audience,
                true,
                true,
                Money.usd("500.00"),
                "v1",
                Bearer.PLATFORM,
                1L));
        admin.changeTemplateStatus(seller, id, TemplateStatus.ACTIVE, 1L);
        return id;
    }

    BuyerCouponApi.CouponView claim(long buyer, long templateId) {
        return buyers.claim(new BuyerCouponApi.ClaimCommand(
                UUID.randomUUID().toString(),
                buyer,
                templateId,
                new PromotionCalcApi.ClientContext("dev-" + buyer, null)));
    }

    String couponStatus(long couponId) {
        return jdbc.sql("SELECT status FROM coupon WHERE id = ?")
                .param(couponId)
                .query(String.class)
                .single();
    }

    BigDecimal used(String table, long id) {
        return jdbc.sql("SELECT used_amount FROM " + table + " WHERE id = ?")
                .param(id)
                .query(BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 1. 满减 + 券：领取、试算、锁定、核销、退款

    @Test
    @Order(1)
    void thresholdAndCouponLockUseAndRefundReturnsCoupon() {
        long seller = next();
        long buyer = next();
        long promo = thresholdPromotion(seller, "100.00", "10.00", "1000.00");
        long tpl = template(seller, CouponType.AMOUNT_OFF, "5.00", Distribution.CLAIM, 1, null);

        // 领券中心可见；领取幂等；超每人限领拒绝
        assertThat(buyers.listClaimable(buyer, null)).anyMatch(c -> c.templateId() == tpl && !c.claimed());
        String requestId = "claim-" + buyer;
        BuyerCouponApi.CouponView c = buyers.claim(new BuyerCouponApi.ClaimCommand(requestId, buyer, tpl, null));
        assertThat(buyers.claim(new BuyerCouponApi.ClaimCommand(requestId, buyer, tpl, null))
                        .couponId())
                .isEqualTo(c.couponId());
        assertThatThrownBy(() -> claim(buyer, tpl))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_CLAIM_LIMIT.code()));
        assertThat(buyers.listClaimable(buyer, null)).anyMatch(x -> x.templateId() == tpl && x.claimed());
        assertThat(events.of(CouponIssued.class)).anyMatch(e -> e.couponId() == c.couponId());

        // 专题示例：A 80 × 1、B 15 × 2；满 100 减 10；券减 5
        List<QuoteLine> lines = List.of(line("A", seller, "80.00", 1), line("B", seller, "30.00", 2));
        QuoteResult q = calc.quote(request(QuoteMode.CONFIRM, buyer, lines, List.of(), null, null));
        assertThat(q.totalDiscount()).isEqualTo(Money.usd("15.00"));
        assertThat(q.chosen().couponId()).isEqualTo(c.couponId());
        assertThat(q.lineAllocations())
                .extracting(a -> a.kind() + ":" + a.lineKey() + ":" + a.amount().toPlainString())
                .containsExactlyInAnyOrder(
                        "ORDER_PROMO:A:7.27", "ORDER_PROMO:B:2.73", "COUPON:A:3.64", "COUPON:B:1.36");
        assertThat(query.tagsByOffers(List.of())).isEmpty();

        String parent = "PP" + buyer;
        // 期望金额不一致：拒绝
        assertThatThrownBy(() -> calc.lock(new LockCommand(
                        parent, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), Money.usd("14.00"))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_QUOTE_CHANGED.code()));
        calc.lock(new LockCommand(
                parent, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), Money.usd("15.00")));
        // 重放幂等，不重复占预算
        calc.lock(new LockCommand(
                parent, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), Money.usd("15.00")));
        assertThat(couponStatus(c.couponId())).isEqualTo("LOCKED");
        assertThat(used("promotion", promo)).isEqualByComparingTo("10.00");
        assertThat(used("coupon_template", tpl)).isEqualByComparingTo("5.00");
        assertThat(calc.getUsage(parent).status()).isEqualTo("LOCKED");
        // 其他订单看到券被锁
        QuoteResult other = calc.quote(request(QuoteMode.CONFIRM, buyer, lines, List.of(), null, null));
        assertThat(other.couponOptions())
                .singleElement()
                .satisfies(o -> assertThat(o.usable()).isFalse());

        calc.markUsed(parent);
        calc.markUsed(parent);
        assertThat(couponStatus(c.couponId())).isEqualTo("USED");
        assertThat(buyers.myCoupons(buyer, CouponTab.USED, new PageQuery(1, 20)).items())
                .singleElement()
                .satisfies(v -> assertThat(v.usedOrderNo()).isEqualTo(parent));

        // 部分退款：记已退分摊，不返还券
        calc.onRefund(new PromotionCalcApi.RefundNotice(
                parent,
                "AS1-" + buyer,
                false,
                List.of(
                        new PromotionCalcApi.LineAllocation(
                                "B", PromoKind.ORDER_PROMO, null, promo, Money.usd("1.36"), Bearer.PLATFORM, null),
                        new PromotionCalcApi.LineAllocation(
                                "B", PromoKind.COUPON, null, c.couponId(), Money.usd("0.68"), Bearer.PLATFORM, null)),
                "self.vsmall.2c"));
        calc.onRefund(new PromotionCalcApi.RefundNotice(
                parent,
                "AS1-" + buyer,
                false,
                List.of(new PromotionCalcApi.LineAllocation(
                        "B", PromoKind.ORDER_PROMO, null, promo, Money.usd("1.36"), Bearer.PLATFORM, null)),
                "self.vsmall.2c"));
        assertThat(couponStatus(c.couponId())).isEqualTo("USED");
        assertThat(jdbc.sql(
                                "SELECT refunded_amount FROM promotion_usage WHERE parent_order_no = ? AND ref_type = 'PROMOTION'")
                        .param(parent)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("1.36");
        // 整单全额退款：券回到可用，发 CouponReturned；预算不返还
        calc.onRefund(new PromotionCalcApi.RefundNotice(parent, "AS2-" + buyer, true, List.of(), "self.vsmall.2c"));
        assertThat(couponStatus(c.couponId())).isEqualTo("AVAILABLE");
        assertThat(events.of(CouponReturned.class)).anyMatch(e -> e.couponId() == c.couponId());
        assertThat(used("promotion", promo)).isEqualByComparingTo("10.00");
        assertThat(calc.checkGiftReturn(new PromotionCalcApi.GiftReturnQuery(parent, List.of()))
                        .items())
                .isEmpty();
        calc.dropGift(parent, "gift:x");

        // 运营数据：已用 − 已退
        PromotionAdminApi.PromotionStatsView stats =
                admin.stats(new PromotionAdminApi.StatsQuery(seller, "PROMOTION", promo, null, null));
        assertThat(stats.discountTotal()).isEqualTo(Money.usd("10.00"));
        assertThat(stats.netDiscount()).isEqualTo(Money.usd("8.64"));
        assertThat(admin.stats(new PromotionAdminApi.StatsQuery(seller, "COUPON_TEMPLATE", tpl, null, null))
                        .issued())
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 2. 关单释放

    @Test
    @Order(2)
    void releaseReturnsCouponAndBudgetAndWritesTombstone() {
        long seller = next();
        long buyer = next();
        long promo = thresholdPromotion(seller, "50.00", "5.00", "100.00");
        long tpl = template(seller, CouponType.PERCENT_OFF, null, Distribution.CLAIM, 2, null);
        BuyerCouponApi.CouponView c = claim(buyer, tpl);
        List<QuoteLine> lines = List.of(line("A", seller, "60.00", 1));
        QuoteRequest req = request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null);
        QuoteResult q = calc.quote(req);
        // 60 − 5 = 55 × 10% = 5.50
        assertThat(q.totalDiscount()).isEqualTo(Money.usd("10.50"));
        String parent = "PR" + buyer;
        calc.lock(new LockCommand(parent, req, q.totalDiscount()));
        calc.release(parent);
        calc.release(parent);
        assertThat(couponStatus(c.couponId())).isEqualTo("AVAILABLE");
        assertThat(used("promotion", promo)).isEqualByComparingTo("0");
        assertThat(used("coupon_template", tpl)).isEqualByComparingTo("0");
        assertThat(calc.getUsage(parent).aborted()).isTrue();
        assertThatThrownBy(() -> calc.lock(new LockCommand(parent, req, q.totalDiscount())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_ORDER_ABORTED.code()));
        // 运营作废可用券；已作废幂等
        admin.voidCoupon(seller, c.couponId(), "test", 1L);
        admin.voidCoupon(seller, c.couponId(), "test", 1L);
        assertThat(couponStatus(c.couponId())).isEqualTo("VOIDED");
        assertThat(admin.listCoupons(seller, buyer, null, new PageQuery(1, 20)).items())
                .hasSize(1);
    }

    // ---------------------------------------------------------------- 3. 预算并发

    @Test
    @Order(3)
    void concurrentLocksNeverExceedBudget() throws Exception {
        long seller = next();
        long promo = thresholdPromotion(seller, "50.00", "10.00", "25.00");
        int n = 6;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long buyer = next();
            results.add(pool.submit(() -> {
                start.await();
                try {
                    calc.lock(new LockCommand(
                            "PC" + buyer,
                            request(
                                    QuoteMode.SUBMIT,
                                    buyer,
                                    List.of(line("A", seller, "60.00", 1)),
                                    List.of(),
                                    null,
                                    null),
                            Money.usd("10.00")));
                    return true;
                } catch (BizException e) {
                    assertThat(e.code())
                            .isIn(PromotionError.PROMO_LOCK_FAILED.code(), PromotionError.PROMO_QUOTE_CHANGED.code());
                    return false;
                }
            }));
        }
        start.countDown();
        int ok = 0;
        for (Future<Boolean> f : results) {
            ok += f.get() ? 1 : 0;
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(2);
        assertThat(used("promotion", promo)).isEqualByComparingTo("20.00");
        assertThat(events.of(BudgetAlert.class)).anyMatch(e -> e.refId() == promo && e.percent() == 80);
    }

    // ---------------------------------------------------------------- 4. 优惠码

    @Test
    @Order(4)
    void promoCodeValidatedAtQuoteRedeemedAtLockAndVoidedOnRelease() {
        long seller = next();
        long buyer = next();
        long tpl = template(seller, CouponType.AMOUNT_OFF, "3.00", Distribution.CODE, 1, null);
        String code = "SAVE" + (seller % 100000);
        PromotionAdminApi.CodeBatchView batch = admin.generateCodes(new PromotionAdminApi.GenerateCodesCommand(
                "B" + seller, seller, tpl, CodeKind.PUBLIC, code.toLowerCase(), null, 100, Money.usd("50.00"), 1L));
        assertThat(batch.count()).isEqualTo(1);
        List<QuoteLine> lines = List.of(line("A", seller, "20.00", 1));
        QuoteResult bad = calc.quote(request(QuoteMode.CONFIRM, buyer, lines, List.of(), null, "NOPE" + seller));
        assertThat(bad.promoCode().valid()).isFalse();
        QuoteRequest req = request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, code.toLowerCase());
        QuoteResult q = calc.quote(req);
        assertThat(q.promoCode().valid()).isTrue();
        assertThat(q.totalDiscount()).isEqualTo(Money.usd("3.00"));
        assertThat(q.applied())
                .singleElement()
                .satisfies(a -> assertThat(a.refType()).isEqualTo("PROMO_CODE"));

        String parent = "PK" + buyer;
        calc.lock(new LockCommand(parent, req, Money.usd("3.00")));
        Map<String, Object> redeemed = jdbc.sql("SELECT id, redeemed_count, used_amount FROM promo_code WHERE code = ?")
                .param(code)
                .query()
                .singleRow();
        assertThat(redeemed.get("redeemed_count")).isEqualTo(1);
        long codeCoupon = jdbc.sql("SELECT id FROM coupon WHERE buyer_id = ? AND source = 'CODE'")
                .param(buyer)
                .query(Long.class)
                .single();
        assertThat(couponStatus(codeCoupon)).isEqualTo("LOCKED");
        calc.release(parent);
        assertThat(couponStatus(codeCoupon)).isEqualTo("VOIDED");
        assertThat(jdbc.sql("SELECT redeemed_count FROM promo_code WHERE code = ?")
                        .param(code)
                        .query(Integer.class)
                        .single())
                .isZero();
        // 关单后同一买家可再次用同一个码（码券的身份计数与发放量已退回）
        calc.lock(new LockCommand(parent + "B", req, Money.usd("3.00")));
        assertThat(jdbc.sql("SELECT redeemed_count FROM promo_code WHERE code = ?")
                        .param(code)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        calc.release(parent + "B");

        // 同一设备换账号兑换同一个码（每人限 1）：第二次失败且整体回滚，不留券、不加兑换次数
        long devA = next();
        long devB = next();
        PromotionCalcApi.ClientContext shared =
                new PromotionCalcApi.ClientContext("shared-device-" + seller, "10.0.0.9");
        buyers.redeemCode(new BuyerCouponApi.RedeemCodeCommand("rdA-" + devA, devA, code, shared, null));
        int before = jdbc.sql("SELECT redeemed_count FROM promo_code WHERE code = ?")
                .param(code)
                .query(Integer.class)
                .single();
        assertThatThrownBy(() -> buyers.redeemCode(
                        new BuyerCouponApi.RedeemCodeCommand("rdB-" + devB, devB, code, shared, null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_CLAIM_LIMIT.code()));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM coupon WHERE buyer_id = ?")
                        .param(devB)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT redeemed_count FROM promo_code WHERE code = ?")
                        .param(code)
                        .query(Integer.class)
                        .single())
                .isEqualTo(before);

        // 我的券主动兑换：立即生成可用券，幂等
        long buyer2 = next();
        BuyerCouponApi.RedeemCodeCommand redeem =
                new BuyerCouponApi.RedeemCodeCommand("rd-" + buyer2, buyer2, code, null, null);
        BuyerCouponApi.CouponView v = buyers.redeemCode(redeem);
        assertThat(v.status()).isEqualTo(CouponStatus.AVAILABLE);
        assertThat(buyers.redeemCode(redeem).couponId()).isEqualTo(v.couponId());
        assertThatThrownBy(() -> buyers.redeemCode(
                        new BuyerCouponApi.RedeemCodeCommand("rd2-" + buyer2, buyer2, "ZZZ", null, null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_CODE_INVALID.code()));

        // 一次性码批次：去易混字符、可下载、可停用
        PromotionAdminApi.CodeBatchView oneTime = admin.generateCodes(new PromotionAdminApi.GenerateCodesCommand(
                "O" + seller, seller, tpl, CodeKind.ONE_TIME, null, 3, null, null, 1L));
        assertThat(oneTime.count()).isEqualTo(3);
        assertThat(admin.generateCodes(new PromotionAdminApi.GenerateCodesCommand(
                                "O" + seller, seller, tpl, CodeKind.ONE_TIME, null, 3, null, null, 1L))
                        .count())
                .isEqualTo(3);
        List<String> codes = admin.listBatchCodes(seller, "O" + seller);
        assertThat(codes).hasSize(3).allMatch(s -> s.matches("[A-HJ-NP-Z2-9]{12}"));
        long codeId = (Long) redeemed.get("id");
        admin.disableCode(seller, codeId, 1L);
        assertThat(calc.quote(request(QuoteMode.CONFIRM, next(), lines, List.of(), null, code))
                        .promoCode()
                        .valid())
                .isFalse();
        assertThat(admin.listCodes(seller, tpl, new PageQuery(1, 20)).total()).isEqualTo(4);
    }

    // ---------------------------------------------------------------- 5. 包邮与运费券

    @Test
    @Order(5)
    void freeShippingAndShippingCoupon() {
        long seller = next();
        long buyer = next();
        long fs = admin.savePromotion(new PromotionAdminApi.PromotionUpsertCommand(
                null,
                null,
                seller,
                PromotionType.FREE_SHIPPING,
                "Free shipping 35",
                ALL,
                null,
                new FreeShippingRule(Money.usd("35.00"), Set.of()),
                null,
                true,
                false,
                null,
                "v1",
                Instant.now().minusSeconds(60),
                null,
                null,
                Bearer.SELLER,
                1L));
        admin.changePromotionStatus(seller, fs, PromotionStatus.ACTIVE, 1L);
        long shipTpl = template(seller, CouponType.SHIPPING_OFF, null, Distribution.CLAIM, 1, null);
        BuyerCouponApi.CouponView ship = claim(buyer, shipTpl);
        List<FreightGroup> freights = List.of(
                new FreightGroup("G1", seller, "STANDARD", Money.usd("6.99")),
                new FreightGroup("G2", seller, "STANDARD", Money.usd("3.01")));
        // 满 35 包邮：运费券无增益，不占用
        QuoteResult free = calc.quote(
                request(QuoteMode.CONFIRM, buyer, List.of(line("A", seller, "40.00", 1)), freights, null, null));
        assertThat(free.freightAllocations()).extracting(f -> f.refType()).containsOnly("PROMOTION");
        assertThat(free.chosen().shippingCouponId()).isNull();
        // 不满 35：用运费券，按分组运费分摊
        QuoteResult withCoupon = calc.quote(
                request(QuoteMode.CONFIRM, buyer, List.of(line("A", seller, "20.00", 1)), freights, null, null));
        assertThat(withCoupon.chosen().shippingCouponId()).isEqualTo(ship.couponId());
        assertThat(withCoupon.totalDiscount()).isEqualTo(Money.usd("10.00"));
        assertThat(withCoupon.nudges()).anyMatch(n -> n.kind() == PromoKind.SHIPPING_PROMO);
        String parent = "PS" + buyer;
        calc.lock(new LockCommand(
                parent,
                request(QuoteMode.SUBMIT, buyer, List.of(line("A", seller, "20.00", 1)), freights, null, null),
                Money.usd("10.00")));
        assertThat(couponStatus(ship.couponId())).isEqualTo("LOCKED");
        assertThat(admin.getPromotion(seller, fs).status()).isEqualTo(PromotionStatus.ACTIVE);
        assertThat(admin.listPromotions(
                                new PromotionAdminApi.PromotionQuery(
                                        seller, PromotionType.FREE_SHIPPING, PromotionStatus.ACTIVE, null),
                                new PageQuery(1, 20))
                        .total())
                .isEqualTo(1);
        admin.changePromotionStatus(seller, fs, PromotionStatus.PAUSED, 1L);
        assertThat(events.of(PromotionChanged.class))
                .anyMatch(e -> e.promotionId() == fs && e.status().equals("PAUSED"));
    }

    // ---------------------------------------------------------------- 6. 赔付券、补发、付款身份复核

    @Test
    @Order(6)
    void compensationSingleIssueAndPaymentIdentityCheck() {
        long buyer = next();
        BuyerCouponApi.CouponView comp = admin.issueCompensationCoupon(
                new PromotionAdminApi.CompensationCouponCommand("CMP" + buyer, buyer, Money.usd("12.50"), null, 0));
        assertThat(comp.purpose()).isEqualTo(CouponPurpose.COMPENSATION);
        assertThat(comp.faceValue()).isEqualTo(Money.usd("12.50"));
        assertThat(admin.issueCompensationCoupon(new PromotionAdminApi.CompensationCouponCommand(
                                "CMP" + buyer, buyer, Money.usd("12.50"), null, 0))
                        .couponId())
                .isEqualTo(comp.couponId());
        assertThat(Duration.between(comp.validFrom(), comp.validTo()).toDays()).isEqualTo(365);

        long seller = next();
        long tpl = template(seller, CouponType.AMOUNT_OFF, "4.00", Distribution.ISSUE, 1, null);
        PromotionAdminApi.IssueBatchView single = admin.issue(new PromotionAdminApi.IssueCommand(
                "IS" + buyer, seller, tpl, new PromotionAdminApi.IssueTarget.Single(buyer, "CASE1"), false, 1L));
        assertThat(single.status()).isEqualTo("DONE");
        assertThat(single.issued()).isEqualTo(1);
        assertThat(admin.getIssueBatch(seller, "IS" + buyer).issued()).isEqualTo(1);
        long buyer2 = next();
        PromotionAdminApi.IssueBatchView list = admin.issue(new PromotionAdminApi.IssueCommand(
                "IL" + buyer, seller, tpl, new PromotionAdminApi.IssueTarget.BuyerList(List.of(buyer2)), false, 1L));
        assertThat(list.status()).isEqualTo("PENDING");
        assertThatThrownBy(() -> admin.issue(new PromotionAdminApi.IssueCommand(
                        "IG" + buyer, seller, tpl, new PromotionAdminApi.IssueTarget.Segment("VIP"), false, 1L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_RULE_INVALID.code()));

        // 同一支付方式身份：第一个父单通过并计数，另一买家的同模板券被拒（每人限领 1）
        long issued = buyers.myCoupons(buyer, CouponTab.AVAILABLE, new PageQuery(1, 20)).items().stream()
                .filter(c -> c.templateId() == tpl)
                .findFirst()
                .orElseThrow()
                .couponId();
        List<QuoteLine> lines = List.of(line("A", seller, "30.00", 1));
        calc.lock(new LockCommand(
                "PI" + buyer, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), Money.usd("4.00")));
        assertThat(couponStatus(issued)).isEqualTo("LOCKED");
        assertThat(calc.checkIdentityOnPay("PI" + buyer, "card-fp-1").allowed()).isTrue();
        assertThat(calc.checkIdentityOnPay("PI" + buyer, "card-fp-1").allowed()).isTrue();
        admin.issue(new PromotionAdminApi.IssueCommand(
                "IS" + buyer2, seller, tpl, new PromotionAdminApi.IssueTarget.Single(buyer2, null), false, 1L));
        calc.lock(new LockCommand(
                "PI" + buyer2, request(QuoteMode.SUBMIT, buyer2, lines, List.of(), null, null), Money.usd("4.00")));
        PromotionCalcApi.IdentityCheckResult denied = calc.checkIdentityOnPay("PI" + buyer2, "card-fp-1");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.reasonCode()).isEqualTo(PromotionError.PROMO_CLAIM_LIMIT_BY_PAYMENT.code());
        assertThat(calc.checkIdentityOnPay("PI" + buyer2, null).allowed()).isTrue();
    }

    // ---------------------------------------------------------------- 6b. 赔付券部分退款补发（检查表 D5，变更 iteration-4 #400）

    @Test
    @Order(6)
    void compensationCouponPartialRefundReissuesAnEqualCoupon() {
        long buyer = next();
        BuyerCouponApi.CouponView comp = admin.issueCompensationCoupon(
                new PromotionAdminApi.CompensationCouponCommand("CMR" + buyer, buyer, Money.usd("10.00"), null, 0));
        List<QuoteLine> lines = List.of(line("A", 1L, "30.00", 1), line("B", 1L, "30.00", 1));
        String parent = "PCR" + buyer;
        QuoteResult q = calc.quote(request(QuoteMode.CONFIRM, buyer, lines, List.of(), null, null));
        assertThat(q.chosen().couponId()).isEqualTo(comp.couponId());
        calc.lock(new LockCommand(
                parent, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), q.totalDiscount()));
        calc.markUsed(parent);
        assertThat(couponStatus(comp.couponId())).isEqualTo("USED");

        // 部分退款（B 行，赔付券分摊 5.00）：原券不返还，补发一张 5.00 赔付券；同一售后单重放不重复
        PromotionCalcApi.RefundNotice partial = new PromotionCalcApi.RefundNotice(
                parent,
                "ASR1-" + buyer,
                false,
                List.of(new PromotionCalcApi.LineAllocation(
                        "B", PromoKind.COUPON, null, comp.couponId(), Money.usd("5.00"), Bearer.PLATFORM, null)),
                "self.vsmall.2c");
        calc.onRefund(partial);
        calc.onRefund(partial);
        assertThat(couponStatus(comp.couponId())).isEqualTo("USED");
        List<java.util.Map<String, Object>> reissued = jdbc.sql(
                        "SELECT face_value, status, template_id, valid_from, valid_to FROM coupon WHERE buyer_id = ? AND issue_batch_no = ?")
                .params(buyer, "REISSUE:ASR1-" + buyer + ":" + comp.couponId())
                .query()
                .listOfRows();
        assertThat(reissued).singleElement().satisfies(r -> {
            assertThat((BigDecimal) r.get("face_value")).isEqualByComparingTo("5.00");
            assertThat(r.get("status")).isEqualTo("AVAILABLE");
            assertThat(((Number) r.get("template_id")).longValue()).isEqualTo(1L);
        });
        assertThat(events.of(CouponIssued.class))
                .anyMatch(e -> e.buyerId() == buyer
                        && e.purpose().equals("COMPENSATION")
                        && e.faceValue().equals(Money.usd("5.00")));

        // 之后整单退完（模板 returnOnRefund）：此前已补发，不整张返还原券，补发本次 5.00
        calc.onRefund(new PromotionCalcApi.RefundNotice(
                parent,
                "ASR2-" + buyer,
                true,
                List.of(new PromotionCalcApi.LineAllocation(
                        "A", PromoKind.COUPON, null, comp.couponId(), Money.usd("5.00"), Bearer.PLATFORM, null)),
                "self.vsmall.2c"));
        assertThat(couponStatus(comp.couponId())).isEqualTo("USED");
        assertThat(jdbc.sql(
                                "SELECT COALESCE(SUM(face_value), 0) FROM coupon WHERE buyer_id = ? AND issue_batch_no LIKE 'REISSUE:%'")
                        .param(buyer)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("10.00");
    }

    // ---------------------------------------------------------------- 7. 新客券与生命周期

    @Test
    @Order(7)
    void newBuyerCouponFollowsLifecycle() {
        long seller = next();
        long buyer = next();
        assertThat(lifecycle.get(buyer).stage()).isEqualTo(CustomerStage.NEW);
        long tpl = template(
                seller, CouponType.AMOUNT_OFF, "5.00", Distribution.CLAIM, 1, new AudienceRule(true, Set.of(), false));
        BuyerCouponApi.CouponView c = claim(buyer, tpl);
        List<QuoteLine> lines = List.of(line("A", seller, "30.00", 1));
        String parent = "PN" + buyer;
        calc.lock(new LockCommand(
                parent, request(QuoteMode.SUBMIT, buyer, lines, List.of(), null, null), Money.usd("5.00")));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM new_buyer_quota WHERE parent_order_no = ?")
                        .param(parent)
                        .query(Long.class)
                        .single())
                .isPositive();

        tx.executeWithoutResult(s -> publisher.publishEvent(new OrderPaid(
                DomainEvent.newEventId(),
                "S" + buyer,
                Instant.now(),
                parent,
                1,
                buyer,
                seller,
                FulfillmentType.PHYSICAL,
                "PAY" + buyer,
                "ch_x",
                Money.usd("25.00"),
                Instant.now(),
                List.of(
                        new OrderPaid.AmountDetailBrief(buyer + 1, "ITEM_PRICE", "", null, null, Money.usd("30.00")),
                        new OrderPaid.AmountDetailBrief(
                                buyer + 1,
                                "COUPON",
                                String.valueOf(c.couponId()),
                                "PLATFORM",
                                "MARKETING",
                                Money.usd("-5.00"))),
                List.of(new OrderLineBrief(
                        "S" + buyer,
                        buyer + 1,
                        "GOODS",
                        null,
                        1L,
                        1L,
                        "t",
                        null,
                        Quantity.ONE,
                        Money.usd("30.00"),
                        Money.usd("25.00"),
                        Map.of())),
                Money.usd("30.00"),
                Money.usd("5.00"),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(lifecycle.get(buyer).stage()).isEqualTo(CustomerStage.ACTIVE);
            assertThat(couponStatus(c.couponId())).isEqualTo("USED");
        });
        assertThat(lifecycle.batchGet(List.of(buyer)).get(buyer).firstPaidAt()).isNotNull();
        assertThat(jdbc.sql("SELECT status FROM new_buyer_quota WHERE parent_order_no = ?")
                        .param(parent)
                        .query(String.class)
                        .list())
                .containsOnly("USED");
        // 已不是新客：新客券模板不再出现在领券中心
        assertThat(buyers.listClaimable(buyer, null)).noneMatch(x -> x.templateId() == tpl);
    }
}
