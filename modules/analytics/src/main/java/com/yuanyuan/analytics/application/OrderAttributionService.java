package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AttributionQueryApi;
import com.yuanyuan.analytics.domain.AttributionModels;
import com.yuanyuan.analytics.domain.SourceClassifier;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository.AttributionRow;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository.TouchpointRow;
import com.yuanyuan.analytics.infrastructure.ProductTrafficRepository;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 订单归因（引流页「来源归因」4；平台 SPI 计划 K1 步骤 8）：订阅 OrderPaid（每个子单一条，消费者 analytics.attribution，按 eventId 幂等），
 * 取子单保存的匿名访客 id 写 ana_order_anon，再取支付前窗口内该匿名 id 或该用户的触点，按三种模型写 ana_order_attribution。
 * 归因金额 = 商品金额 − 优惠（OrderPaid.itemAmount − discountAmount，不含运费、税与州规定费用；discountAmount 为正数，含运费优惠）。
 * 开关 analytics.attribution 关闭时直接确认消费、不写表（之后打开不补算）。
 */
@Service
class OrderAttributionService implements AttributionQueryApi {

    static final String FLAG = "analytics.attribution";
    static final String LISTENER = "analytics.attribution";
    /** 单笔订单参与归因的触点上限（取支付前最近的）。 */
    static final int MAX_TOUCHES = 200;

    private final AnalyticsRepository repo;
    private final OrderAttributionQueryApi orders;
    private final ConsumedEventGuard guard;
    private final FeatureFlags flags;
    private final SysConfig config;
    private final IdGenerator ids;
    private final Clock clock;
    private ProductTrafficRepository offers;

    OrderAttributionService(
            AnalyticsRepository repo,
            OrderAttributionQueryApi orders,
            ConsumedEventGuard guard,
            FeatureFlags flags,
            SysConfig config,
            IdGenerator ids,
            Clock clock) {
        this.repo = repo;
        this.orders = orders;
        this.guard = guard;
        this.flags = flags;
        this.config = config;
        this.ids = ids;
        this.clock = clock;
    }

    /** 商品行快照（平台 SPI 计划 X1）；setter 注入，不改 K1 的构造器。 */
    @org.springframework.beans.factory.annotation.Autowired
    void setOfferRepository(ProductTrafficRepository offers) {
        this.offers = offers;
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (e.testOrder() || !flags.isOn(FLAG)) {
            return;
        }
        if (!guard.firstTime(e.eventId(), LISTENER)) {
            return;
        }
        attribute(e);
    }

    /** 付款后才标为测试单：删掉这个子单的归因与商品行快照，渠道与选品报表都从这些表汇总（变更 iteration-5 #1056）。 */
    @ApplicationModuleListener
    void on(OrderMarkedTest e) {
        if (!guard.firstTime(e.eventId(), LISTENER + ".markedTest")) {
            return;
        }
        repo.deleteOrder(e.bizNo());
        if (offers != null) {
            offers.deleteOrder(e.bizNo());
        }
    }

    void attribute(OrderPaid e) {
        String orderNo = e.bizNo();
        if (repo.attributed(orderNo)) {
            return;
        }
        Instant paidAt = e.paidAt() == null ? e.occurredAt() : e.paidAt();
        String anonId =
                orders.anonIdOf(orderNo).filter(TouchpointService::validAnonId).orElse(null);
        var now = TouchpointService.utc(clock.instant());
        var paid = TouchpointService.utc(paidAt);
        repo.insertOrderAnon(orderNo, anonId, e.userId(), e.bizCode(), paid, now);
        repo.markOrderMeta(orderNo, e.parentOrderNo(), e.isFirstPaidOrderOfAccount());
        if (offers != null) {
            offers.insertOfferLines(offerLines(e), paid, now);
        }
        Duration window = config.getDuration("analytics.attribution.window", Duration.ofDays(30));
        List<TouchpointRow> touches =
                repo.touchpointsFor(anonId, e.userId(), TouchpointService.utc(paidAt.minus(window)), paid, MAX_TOUCHES);
        Map<Long, TouchpointRow> byId = new HashMap<>();
        touches.forEach(t -> byId.put(t.id(), t));
        List<AttributionModels.Touch> input = touches.stream()
                .map(t -> new AttributionModels.Touch(t.id(), t.occurredAt().toInstant(ZoneOffset.UTC), t.direct()))
                .toList();
        Money revenue = revenue(e);
        for (AttributionModels.Share s : AttributionModels.compute(input, paidAt, window, revenue)) {
            TouchpointRow t = s.touchpointId() == null ? null : byId.get(s.touchpointId());
            repo.insertAttribution(
                    new AttributionRow(
                            ids.nextId(),
                            orderNo,
                            s.model(),
                            s.touchpointId(),
                            t == null ? SourceClassifier.DIRECT : t.source(),
                            t == null ? "none" : t.medium(),
                            t == null ? null : t.campaign(),
                            t == null ? null : t.content(),
                            s.weight(),
                            s.revenue().amount(),
                            s.revenue().currency().getCurrencyCode(),
                            e.bizCode(),
                            paid),
                    now);
        }
    }

    /** 子单商品行快照（平台 SPI 计划 X1：选品站内来源按商品读归因订单）；只取有商品 id 的行，数量取整。 */
    static List<ProductTrafficRepository.OfferLine> offerLines(OrderPaid e) {
        if (e.lines() == null) {
            return List.of();
        }
        return e.lines().stream()
                .filter(l -> l.productId() > 0)
                .map(l -> new ProductTrafficRepository.OfferLine(
                        e.bizNo(),
                        l.itemId(),
                        l.offerId(),
                        l.productId(),
                        l.title() == null
                                ? ""
                                : l.title().length() > 255 ? l.title().substring(0, 255) : l.title(),
                        l.quantity() == null ? 1 : l.quantity().value().intValue()))
                .toList();
    }

    static Money revenue(OrderPaid e) {
        Money item = e.itemAmount() == null ? Money.zero(SiteContext.currency()) : e.itemAmount();
        Money discount = e.discountAmount() == null ? Money.zero(SiteContext.currency()) : e.discountAmount();
        Money r = item.minus(discount);
        return r.isNegative() ? Money.zero(SiteContext.currency()) : r;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AttributionView> byOrder(String orderNo) {
        return repo.attributionsOf(orderNo).stream()
                .map(r -> new AttributionView(
                        r.orderNo(),
                        r.model(),
                        r.touchpointId(),
                        r.source(),
                        r.medium(),
                        r.campaign(),
                        r.content(),
                        r.weight(),
                        Money.of(r.revenue(), Currency.getInstance(r.currency())),
                        r.bizCode()))
                .toList();
    }
}
