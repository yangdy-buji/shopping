package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.config.api.ShipNodeType;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.BizCodes;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.infrastructure.AmountDetailMapper;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderTagMapper;
import com.yuanyuan.trade.infrastructure.OrderTagRow;
import com.yuanyuan.trade.infrastructure.ParentOrderMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 落单（交易“提交订单 submit”第 2–6 步；订单资源 SPI 的一期形态）：在同一本地事务内按顺序预占资源——10 限购计数、20 待付款配额、30 营销 lock、
 * 40 库存 sourceAndLock、50 上门时段续期——再写父单、子单、订单行、金额明细、订单日志并发布 OrderCreated。任一步失败整体回滚，Redis 计数在回滚回调中扣回。
 * sourceAndLock 的实际发货仓与预拆单不一致时回滚并按价格变化处理（{@link WarehouseChanged}）。
 * 一期不抽出 OrderResourceHandler SPI 与 submit_resource 台账（二期拆分服务时启用，变更 #86）。
 *
 * <p>链路位置：结算会话 → SUBMIT 计价（CheckoutApplicationService.verifySubmit）→ <b>落单（本类）</b> → 事务提交后发起支付。
 * 输入是已通过比对的 SUBMIT 计价结果，本类不再计价：订单金额、金额明细一律取该结果（“订单只保存本次重算的结果”）。
 *
 * <p>为什么在一个本地事务里：一期各模块同进程同库，库存条件更新、营销锁定、订单写入在同一事务内要么全成要么全回滚，
 * 不会产生孤儿预占，因此不需要设计中的 submit_saga 补偿流程（专题 05-废单与资源补偿）。预占顺序 10 → 20 → 30 → 40 与设计
 * OrderResourceHandler.order() 一致：先做便宜且最可能拒绝的本地计数，营销先于库存（先确定最终赠品行），库存最后（行锁持有时间最短）。
 * 库存行锁按 (offer_id, warehouse_id) 升序获取，避免并发下单死锁（04-库存“防超卖与一致性”）。
 *
 * <p>幂等：本方法本身不幂等，由调用方保证同一 submitToken 只进入一次（处理中标记 + parent_order.uk_submit_token 唯一键）；
 * 库存 sourceAndLock、营销 lock 都以父单号为幂等键。OrderCreated 经 Spring Modulith 事件发布登记与本事务同库落盘，至少投递一次。
 */
@Service
public class OrderPlacementService {

    /** 匿名访客 id 的格式（买家站 yy_aid：字母数字随机串）；不合格的不保存。 */
    private static final java.util.regex.Pattern ANON_ID = java.util.regex.Pattern.compile("^[A-Za-z0-9-]{16,40}$");

    private final PurchaseLimitService limits;
    private static final String TEST_TAGS = TradeJson.write(Map.of(ExtAudience.TEST, ""));

    private final OrderTagMapper orderTags;
    private final UnpaidQuota unpaid;
    private final PromotionCalcApi promotion;
    private final StockApi stock;
    private final ServiceAppointmentApi appointments;
    private final ProductBuyerApi products;
    private final ParentOrderMapper parents;
    private final TradeOrderMapper orders;
    private final OrderItemMapper items;
    private final AmountDetailMapper details;
    private final TradeSqlMapper sql;
    private final OrderLines lines;
    private final IdGenerator ids;
    private final OrderNumbers orderNumbers;
    private final SysConfig config;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final BizIdentityApi bizIdentities;
    private final MerchantApi merchants;

    OrderPlacementService(
            PurchaseLimitService limits,
            UnpaidQuota unpaid,
            PromotionCalcApi promotion,
            StockApi stock,
            ServiceAppointmentApi appointments,
            ProductBuyerApi products,
            ParentOrderMapper parents,
            TradeOrderMapper orders,
            OrderItemMapper items,
            AmountDetailMapper details,
            TradeSqlMapper sql,
            OrderLines lines,
            IdGenerator ids,
            OrderNumbers orderNumbers,
            SysConfig config,
            ApplicationEventPublisher events,
            Clock clock,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            BizIdentityApi bizIdentities,
            OrderTagMapper orderTags,
            MerchantApi merchants) {
        this.merchants = merchants;
        this.orderTags = orderTags;
        this.extDefinitions = extDefinitions;
        this.bizIdentities = bizIdentities;
        this.limits = limits;
        this.unpaid = unpaid;
        this.promotion = promotion;
        this.stock = stock;
        this.appointments = appointments;
        this.products = products;
        this.parents = parents;
        this.orders = orders;
        this.items = items;
        this.details = details;
        this.sql = sql;
        this.lines = lines;
        this.ids = ids;
        this.orderNumbers = orderNumbers;
        this.config = config;
        this.events = events;
        this.clock = clock;
    }

    /** 实际分配的发货仓与预拆单不一致（回滚后按价格变化处理）。 */
    public static final class WarehouseChanged extends RuntimeException {
        public WarehouseChanged() {
            super("allocation warehouse differs from preview");
        }
    }

    /**
     * 换仓回滚后使库存的选仓预演缓存失效（iteration-4 #295）：按卖家清掉含本单实物 offer 的预演条目，随后按 CONFIRM 重算与买家立即重新确认时
     * 预演按当前库存重新计算，不再拿到 5 分钟内的旧分组而反复 TRADE_PRICE_CHANGED。只清本实例的进程内缓存。
     */
    public void evictPreviews(CheckoutCalculator.Calculation calc) {
        Map<Long, Set<Long>> offersBySeller = new LinkedHashMap<>();
        for (PriceLine l : calc.priced().context().lines()) {
            if (l.fulfillmentType() == FulfillmentType.PHYSICAL && l.itemType() != ItemType.SERVICE) {
                offersBySeller
                        .computeIfAbsent(l.sellerId(), k -> new HashSet<>())
                        .add(l.offerId());
            }
        }
        offersBySeller.forEach(stock::evictPreview);
    }

    /** 落单结果。 */
    public record Placed(String parentOrderNo, List<String> orderNos, Money payAmount, Instant payDeadline) {}

    /** 已尝试占用的资源类型（SubmitAborted.resources），由调用方在失败时读取。 */
    public static final class Attempt {
        public final List<String> resources = new ArrayList<>();
    }

    /** 预生成的单号与行 id：子单号按拆单分组，订单行 id 按计价行（资源预占与落单共用同一套编号）。 */
    private record Keys(
            Map<String, String> orderNoByGroup, Map<String, String> groupByLine, Map<String, Long> itemIds) {

        String orderNoOfLine(String lineKey) {
            return orderNoByGroup.get(groupByLine.get(lineKey));
        }
    }

    /** 库存预占的结果：是否低库存（缩短付款时限）与只缺赠品时被放弃的赠品行。 */
    /** @param warehouseTypes 实际预占仓 id → 仓库类型（WarehouseBrief.type），落单解析业务身份用（供应链 S1） */
    private record StockOutcome(boolean lowStock, Set<String> droppedGiftKeys, Map<Long, String> warehouseTypes) {}

    /**
     * 预占资源并落单（单个本地事务）。
     *
     * <p>前置：{@code calc} 是本会话本次 SUBMIT 计算，已通过快照比对与阻断检查；{@code parentOrderNo} 由调用方生成（废单记录也用它）。
     * 副作用：Redis 限购计数与待付款配额 + 1（回滚时扣回）、营销锁券与名额、库存预占、写 parent_order / trade_order / order_item /
     * order_amount_detail / order_log / submit_saga(DONE)、发布 OrderCreated（购物车据此删行，营销、通知等订阅）。
     *
     * @param anonId 匿名访客 id（可空）：写入各子单 ext_attrs 的 {@code plat.anon_id}，供订单归因（平台 SPI K1）
     * @param attempt 出参：已尝试的资源类型，失败时调用方写入 SubmitAborted
     * @throws WarehouseChanged 实际发货仓与预拆单不同（事务回滚）
     * @throws com.yuanyuan.common.BizException 限购、待付款配额、营销锁定、库存不足（TRADE_STOCK_NOT_ENOUGH）等（事务回滚）
     */
    @Transactional
    public Placed place(
            CheckoutSession session,
            CheckoutCalculator.Calculation calc,
            String parentOrderNo,
            String submitToken,
            String anonId,
            Attempt attempt) {
        TradePriceContext ctx = calc.priced().context();
        PriceResult priced = calc.priced().result();
        ReceiverSnapshot receiver = calc.receiver();
        // 落单用本次计算规范化后的输入：配送方式与子单参数（配送备注等）已按新分组键继承（iteration-4 #283），
        // 会话里保存的原始输入可能仍挂在旧分组键上
        CheckoutSession s = session.withInput(calc.normalizedInput(), session.version());
        Instant now = clock.instant();
        LocalDateTime nowDb = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        long userId = s.userId();
        // 先预生成子单号与订单行 id：库存按订单行返回分配、营销 lineKey、限购记录都要引用它们（06-交易“提交订单”第 3–4 步）
        Keys keys = keys(ctx);
        String addressHash = receiver == null ? null : receiver.normalizedHash();
        String deviceHash = s.deviceId() == null || s.deviceId().isBlank() ? null : Hashes.sha256Hex(s.deviceId());
        // 与预占结果无关的读放在预占之前（变更 iteration-5 #841）：库存预占对库存行 SELECT … FOR UPDATE，锁持有到本事务提交；
        // 原来品牌卡片（商品模块查库）、扩展属性定义、条款版本都在锁库存之后读，热门商品的库存行锁被拉长
        Map<Long, String> brands = brands(ctx);
        Map<String, com.yuanyuan.config.api.ExtDefinitionView> extDefs = extDefinitions.all();
        String termsVersion = LegalVersions.termsVersion(config);

        StockOutcome stockOutcome = reserveResources(
                ctx, priced, receiver, keys, parentOrderNo, userId, addressHash, deviceHash, now, attempt);
        // 只缺赠品时被放弃的赠品行不落单：从计价结果中去掉它们，子单与父单金额随之扣减，与落库的行和明细之和一致（#281）；
        // 赠品单独成组且赠品全被放弃的分组不建子单
        PriceResult r = OrderRows.withoutLines(priced, stockOutcome.droppedGiftKeys());
        Set<String> emptyGroups = emptyGroups(ctx, r, stockOutcome.droppedGiftKeys());

        Instant payDeadline = now.plus(payTimeout(stockOutcome));
        attempt.resources.add("SERVICE_SLOT");
        Map<String, String> appointmentByLine = renewSlots(s, parentOrderNo, payDeadline);
        ParentOrderRow p = insertParent(
                s,
                r,
                parentOrderNo,
                submitToken,
                addressHash,
                deviceHash,
                payDeadline,
                termsVersion,
                TestGoods.any(ctx),
                nowDb);

        Written written = writeOrders(
                s,
                ctx,
                r,
                parentOrderNo,
                receiver,
                keys,
                stockOutcome.droppedGiftKeys(),
                emptyGroups,
                appointmentByLine,
                anonId,
                stockOutcome.warehouseTypes(),
                brands,
                extDefs,
                nowDb);
        List<OrderCreated.AppliedDiscount> discounts =
                writeDetails(r, parentOrderNo, keys, stockOutcome.droppedGiftKeys(), emptyGroups, nowDb);
        sql.insertSaga(parentOrderNo, submitToken, userId, "", "DONE", nowDb);
        List<String> orderNos = orderNos(keys, emptyGroups);
        PriceResult.Totals t = r.totals();
        publishOrderCreated(s, p, parentOrderNo, now, orderNos, written, discounts, t.pay(), payDeadline);
        return new Placed(parentOrderNo, orderNos, t.pay(), payDeadline);
    }

    /** 建了子单的子单号（按分组顺序，跳过整组被放弃的分组）。 */
    private static List<String> orderNos(Keys keys, Set<String> emptyGroups) {
        return keys.orderNoByGroup().entrySet().stream()
                .filter(e -> !emptyGroups.contains(e.getKey()))
                .map(Map.Entry::getValue)
                .toList();
    }

    /** 按固定顺序预占限购计数、待付款配额、营销与库存，返回库存预占结果。 */
    private StockOutcome reserveResources(
            TradePriceContext ctx,
            PriceResult priced,
            ReceiverSnapshot receiver,
            Keys keys,
            String parentOrderNo,
            long userId,
            String addressHash,
            String deviceHash,
            Instant now,
            Attempt attempt) {
        // 资源按固定顺序预占（10 → 20 → 30 → 40）；任一步抛异常整个事务回滚，Redis 计数由各自的回滚回调扣回，
        // attempt.resources 记录已尝试的资源供废单事件（SubmitAborted）使用
        attempt.resources.add("LIMIT_COUNTER");
        reserveLimits(
                ctx, keys, parentOrderNo, new PurchaseLimitService.BuyerIdentity(userId, addressHash, deviceHash), now);
        attempt.resources.add("UNPAID_QUOTA");
        unpaid.acquire(userId, addressHash, deviceHash);
        attempt.resources.add("PROMOTION");
        lockPromotion(ctx, parentOrderNo);
        attempt.resources.add("INVENTORY");
        return lockStock(ctx, priced, receiver, parentOrderNo, keys);
    }

    /** 付款时限：低库存取较短的配置。 */
    private Duration payTimeout(StockOutcome stockOutcome) {
        // 落单：付款时限按是否低库存取不同的 sys_config（低库存缩短，减少恶意占库存；专题 14 §4）。
        // 低库存取预演与实际预占两者之一为真即可（lockStock 合并了两者）
        return stockOutcome.lowStock()
                ? config.getDuration("trade.pay-timeout-low-stock", Duration.ofMinutes(5))
                : config.getDuration("trade.pay-timeout", Duration.ofMinutes(15));
    }

    /** 组装并写入父单，记录下单时接受的条款版本。 */
    private ParentOrderRow insertParent(
            CheckoutSession s,
            PriceResult r,
            String parentOrderNo,
            String submitToken,
            String addressHash,
            String deviceHash,
            Instant payDeadline,
            String termsVersion,
            boolean testOrder,
            LocalDateTime nowDb) {
        ParentOrderRow p = OrderRows.parent(
                ids.nextId(), s, r, parentOrderNo, submitToken, addressHash, deviceHash, payDeadline, nowDb);
        // 下单即接受当时有效的条款：服务端按当前版本记录（隐私与合规“下单时记录所接受的条款版本”，review 跟进 D #204）
        p.termsVersion = termsVersion;
        if (testOrder) {
            p.tags = TEST_TAGS;
        }
        parents.insert(p);
        if (testOrder) {
            tagTest(OrderTagApi.PARENT_ORDER, parentOrderNo, nowDb);
        }
        return p;
    }

    /** 发布 OrderCreated（业务身份取各子单身份的最近公共祖先）。 */
    private void publishOrderCreated(
            CheckoutSession s,
            ParentOrderRow p,
            String parentOrderNo,
            Instant now,
            List<String> orderNos,
            Written written,
            List<OrderCreated.AppliedDiscount> discounts,
            Money pay,
            Instant payDeadline) {
        events.publishEvent(new OrderCreated(
                UUID.randomUUID().toString(),
                parentOrderNo,
                now,
                s.userId(),
                p.source,
                OrderRows.cartItemIds(s),
                orderNos,
                written.briefs(),
                discounts,
                pay,
                payDeadline,
                s.input().orderAttrs(),
                written.orderExtAttrs(),
                p.tags != null,
                BizCodes.commonAncestor(written.bizCodes())));
    }

    /**
     * 行全部是被放弃赠品的分组（赠品单独成组后提交时整组缺货）：不建子单。这类分组的子单级金额（运费、运费税、州规定费用）应为 0
     * （赠品不计运费、计税净额为 0），不为 0 时不能静默丢弃——按换仓回滚，让买家重新确认。
     */
    private static Set<String> emptyGroups(TradePriceContext ctx, PriceResult r, Set<String> droppedGiftKeys) {
        Set<String> out = new HashSet<>();
        if (droppedGiftKeys.isEmpty()) {
            return out;
        }
        for (SplitGroup g : ctx.groups()) {
            if (!droppedGiftKeys.containsAll(g.lineKeys())) {
                continue;
            }
            PriceResult.GroupResult gr = r.groups().stream()
                    .filter(x -> x.groupKey().equals(g.groupKey()))
                    .findFirst()
                    .orElse(null);
            if (gr != null && !gr.payAmount().isZero()) {
                throw new WarehouseChanged();
            }
            out.add(g.groupKey());
        }
        return out;
    }

    /** 落单写入的产出：OrderCreated 需要的行摘要与各子单扩展属性。 */
    private record Written(
            List<OrderLineBrief> briefs, Map<String, Map<String, String>> orderExtAttrs, List<String> bizCodes) {}

    /**
     * 逐个拆单分组写子单、订单日志（CREATE）与订单行；只缺赠品时被放弃的赠品行不落单，整组被放弃的分组不建子单。
     * 子单金额取已扣除被放弃赠品的分组结果（{@link OrderRows#withoutLines}）。
     */
    private Written writeOrders(
            CheckoutSession s,
            TradePriceContext ctx,
            PriceResult r,
            String parentOrderNo,
            ReceiverSnapshot receiver,
            Keys keys,
            Set<String> droppedGiftKeys,
            Set<String> emptyGroups,
            Map<String, String> appointmentByLine,
            String anonId,
            Map<Long, String> warehouseTypes,
            Map<Long, String> brands,
            Map<String, com.yuanyuan.config.api.ExtDefinitionView> extDefs,
            LocalDateTime nowDb) {
        Map<String, PriceResult.GroupResult> groupResults = new HashMap<>();
        r.groups().forEach(g -> groupResults.put(g.groupKey(), g));
        Map<String, PriceResult.LineResult> lineResults = lineResults(r);
        List<OrderLineBrief> briefs = new ArrayList<>();
        Map<String, Map<String, String>> orderExtAttrs = new LinkedHashMap<>();
        List<String> bizCodes = new ArrayList<>();
        for (SplitGroup g : ctx.groups()) {
            if (emptyGroups.contains(g.groupKey())) {
                continue;
            }
            String orderNo = keys.orderNoByGroup().get(g.groupKey());
            TradeOrderRow o = OrderRows.order(
                    ids.nextId(), s, ctx, g, groupResults.get(g.groupKey()), orderNo, parentOrderNo, receiver, nowDb);
            o.bizCode = resolveBizCode(o, g, warehouseTypes);
            o.cooperationMode = merchants.getSeller(o.sellerId).cooperationMode();
            bizCodes.add(o.bizCode);
            boolean hasGroupAttrs = o.extAttrs != null;
            attachAnonId(o, anonId);
            attachPickupTerms(o);
            boolean testOrder = TestGoods.any(ctx);
            if (testOrder) {
                o.tags = TEST_TAGS;
            }
            orders.insert(o);
            if (testOrder) {
                tagTest(OrderTagApi.ORDER, orderNo, nowDb);
            }
            if (hasGroupAttrs) {
                orderExtAttrs.put(orderNo, s.input().groupAttrs().get(g.groupKey()));
            }
            lines.log(
                    orderNo,
                    null,
                    OrderStatus.WAIT_PAY.name(),
                    "CREATE",
                    OperatorType.BUYER.name(),
                    s.userId(),
                    null,
                    nowDb);
            briefs.addAll(writeItems(
                    s, ctx, g, orderNo, keys, lineResults, droppedGiftKeys, appointmentByLine, brands, extDefs, nowDb));
        }
        return new Written(briefs, orderExtAttrs, bizCodes);
    }

    /** 测试单的订单标与订单写在同一事务，付款、履约、统计读到订单时一定带着（变更 iteration-5 #1056）。 */
    private void tagTest(String entityType, String entityNo, LocalDateTime nowDb) {
        OrderTagRow t = new OrderTagRow();
        t.id = ids.nextId();
        t.entityType = entityType;
        t.entityNo = entityNo;
        t.tagCode = ExtAudience.TEST;
        t.value = "";
        t.source = "SYSTEM";
        t.sourceRef = "placement";
        t.createdBy = 0L;
        t.createdAt = nowDb;
        t.updatedAt = nowDb;
        orderTags.upsert(t);
    }

    /** 解析子单的业务身份：按卖家、履约类型与该子单实际预占仓的发货节点类型。 */
    private String resolveBizCode(TradeOrderRow o, SplitGroup g, Map<Long, String> warehouseTypes) {
        // 业务身份（平台 SPI 计划 A3）：每个子单各算各的。发货节点类型取该子单实际预占仓的类型（sourceAndLock 返回的 WarehouseBrief.type；
        // 拆单按仓分组，换仓已在 lockStock 回滚，所以一个子单只有一个仓）：供应商虚拟仓 SUPPLIER → dropship.self.vsmall.2c（供应链 S1，
        // 变更 platform-spi #10、#300 段）；无仓（券码、凭证）或未知类型为空，按普通实物 / 履约类型解析
        String shipNode = g.warehouseId() == null ? null : warehouseTypes.get(g.warehouseId());
        return bizIdentities
                .resolve(
                        o.sellerId,
                        o.fulfillmentType,
                        ShipNodeType.parse(shipNode).orElse(null))
                .code();
    }

    /** 匿名访客 id 合法时写入子单 ext_attrs 的 plat.anon_id。 */
    private static void attachAnonId(TradeOrderRow o, String anonId) {
        if (anonId != null && ANON_ID.matcher(anonId).matches()) {
            // 匿名访客 id 随子单保存（平台 SPI K1，评审页 B10）：系统写入的 plat. 键，不经子单参数白名单，也不进 OrderCreated 的子单参数
            Map<String, String> ext = new LinkedHashMap<>(TradeJson.readStringMap(o.extAttrs));
            ext.put(OrderAttributionQueryApi.ANON_ID_ATTR, anonId);
            o.extAttrs = TradeJson.write(ext);
        }
    }

    /** 自提单记下买家同意的条款版本（提交时已校验，cn-#144）；同意时间即下单时间。 */
    private static void attachPickupTerms(TradeOrderRow o) {
        if (o.pickupStoreId != null) {
            Map<String, String> ext = new LinkedHashMap<>(TradeJson.readStringMap(o.extAttrs));
            ext.put("plat.pickup_terms", CheckoutApi.PICKUP_TERMS);
            o.extAttrs = TradeJson.write(ext);
        }
    }

    /** 写一个子单的订单行（跳过被放弃的赠品行），返回 OrderCreated 用的行摘要。 */
    private List<OrderLineBrief> writeItems(
            CheckoutSession s,
            TradePriceContext ctx,
            SplitGroup g,
            String orderNo,
            Keys keys,
            Map<String, PriceResult.LineResult> lineResults,
            Set<String> droppedGiftKeys,
            Map<String, String> appointmentByLine,
            Map<Long, String> brands,
            Map<String, com.yuanyuan.config.api.ExtDefinitionView> extDefs,
            LocalDateTime nowDb) {
        List<OrderLineBrief> briefs = new ArrayList<>();
        for (String key : g.lineKeys()) {
            if (droppedGiftKeys.contains(key)) {
                continue; // 赠品送完即止：不落单
            }
            PriceLine pl = ctx.line(key).orElseThrow();
            PriceResult.LineResult lr = lineResults.get(key);
            OrderItemRow it = OrderRows.item(
                    keys.itemIds().get(key),
                    pl.parentLineKey() == null ? null : keys.itemIds().get(pl.parentLineKey()),
                    s,
                    ctx,
                    pl,
                    lr,
                    key,
                    orderNo,
                    brands,
                    extDefs,
                    nowDb);
            it.serviceAppointment = appointmentByLine.get(key);
            items.insert(it);
            briefs.add(brief(orderNo, it, pl, lr));
        }
        return briefs;
    }

    /** 已落库订单行的 OrderCreated 行摘要。 */
    private static OrderLineBrief brief(String orderNo, OrderItemRow it, PriceLine pl, PriceResult.LineResult lr) {
        return new OrderLineBrief(
                orderNo,
                it.itemId,
                it.itemType,
                it.parentItemId,
                it.offerId,
                it.productId,
                it.title,
                it.image,
                pl.quantity(),
                lr.unitPrice(),
                lr.payAmount(),
                TradeJson.readStringMap(it.extAttrs),
                it.tags == null ? Map.of() : TradeJson.readStringMap(it.tags),
                it.itemAmount == null ? null : Money.of(it.itemAmount, SiteContext.currency()),
                null);
    }

    /** 子单号按分组逐个占号，订单行 id 按计价行生成；赠品行的 parentItemId 用主行的预生成 id。 */
    private Keys keys(TradePriceContext ctx) {
        Map<String, String> orderNoByGroup = new LinkedHashMap<>();
        Map<String, String> groupByLine = new HashMap<>();
        for (SplitGroup g : ctx.groups()) {
            orderNoByGroup.put(g.groupKey(), orderNumbers.nextOrderNo());
            g.lineKeys().forEach(k -> groupByLine.put(k, g.groupKey()));
        }
        Map<String, Long> itemIds = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            itemIds.put(l.lineKey(), ids.nextId());
        }
        return new Keys(orderNoByGroup, groupByLine, itemIds);
    }

    private static Map<String, PriceResult.LineResult> lineResults(PriceResult r) {
        Map<String, PriceResult.LineResult> out = new HashMap<>();
        r.lines().forEach(l -> out.put(l.lineKey(), l));
        return out;
    }

    /**
     * 10 限购计数：只计主商品（GOODS），按卖家 / 商品 / 类目规则原子校验并累加（专题“防恶意占库存与限购”）。
     * 计数在 Redis 用 Lua 原子“比较并加”，并写 purchase_record；事务回滚时由 PurchaseLimitService 注册的回滚回调扣回 Redis，
     * 进程中断的残留由计数校正任务修正（变更 iteration-2 #100）。超限抛 TRADE_LIMIT_EXCEEDED。
     */
    private void reserveLimits(
            TradePriceContext ctx,
            Keys keys,
            String parentOrderNo,
            PurchaseLimitService.BuyerIdentity buyer,
            Instant now) {
        List<PurchaseLimitService.LimitLine> limitLines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = ctx.facts().offers.get(l.offerId());
            if (l.itemType() == ItemType.GOODS && o != null) {
                limitLines.add(new PurchaseLimitService.LimitLine(
                        l.lineKey(),
                        keys.orderNoOfLine(l.lineKey()),
                        keys.itemIds().get(l.lineKey()),
                        o.sellerId(),
                        o.offerId(),
                        o.productId(),
                        o.categoryId(),
                        l.quantity()));
            }
        }
        limits.reserve(parentOrderNo, buyer, limitLines, now);
    }

    /**
     * 30 营销锁定：用结算时的试算请求以 SUBMIT 模式锁券与名额，营销比对优惠总额，不一致即拒绝（价格变化）。
     * 幂等键是父单号（营销侧按它去重）；落单后关单由营销监听 OrderClosed 释放，事务回滚时营销的锁定随同一事务回滚（同库同事务）。
     * 没有营销试算请求（如营销未参与本次计价）时跳过。
     */
    private void lockPromotion(TradePriceContext ctx, String parentOrderNo) {
        PromotionCalcApi.QuoteRequest req = ctx.facts().quoteRequest;
        if (req == null) {
            return;
        }
        PromotionCalcApi.QuoteRequest submitReq = new PromotionCalcApi.QuoteRequest(
                QuoteMode.SUBMIT,
                req.buyerId(),
                req.currency(),
                req.at(),
                req.lines(),
                req.freights(),
                req.selection(),
                req.promoCode(),
                req.shipTo(),
                req.client(),
                req.unavailableGiftOfferIds());
        Money expectedDiscount =
                ctx.promotionQuote().map(q -> q.totalDiscount()).orElse(Money.zero(SiteContext.currency()));
        promotion.lock(new PromotionCalcApi.LockCommand(parentOrderNo, submitReq, expectedDiscount));
    }

    /**
     * 40 库存：按卖家选仓并预占实物行（主商品与赠品，赠品带 parentItemId）。实际分配仓与预拆单不一致 → {@link WarehouseChanged}（整单回滚，
     * 按价格变化让买家确认新拆单）；只缺赠品 → 营销 dropGift 释放份数、赠品行不落单，主商品照常下单（“赠品送完即止”）。
     */
    private StockOutcome lockStock(
            TradePriceContext ctx, PriceResult r, ReceiverSnapshot receiver, String parentOrderNo, Keys keys) {
        Map<String, PriceResult.LineResult> lineResults = lineResults(r);
        Map<Long, List<StockApi.LockLine>> lockBySeller = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            // 只锁实物 GOODS / GIFT：服务行不占库存（误传库存拒绝 INV_SERVICE_NOT_STOCKED），虚拟商品无库存
            if (l.fulfillmentType() != FulfillmentType.PHYSICAL || l.itemType() == ItemType.SERVICE) {
                continue;
            }
            PriceResult.LineResult lr = lineResults.get(l.lineKey());
            lockBySeller
                    .computeIfAbsent(l.sellerId(), k -> new ArrayList<>())
                    .add(new StockApi.LockLine(
                            keys.orderNoOfLine(l.lineKey()),
                            keys.itemIds().get(l.lineKey()),
                            l.itemType().name(),
                            l.parentLineKey() == null ? null : keys.itemIds().get(l.parentLineKey()),
                            l.offerId(),
                            l.productId(),
                            l.quantity(),
                            // 行金额（ITEM_PRICE）供库存拆仓时按“覆盖金额最多”选主仓
                            lr == null ? Money.zero(SiteContext.currency()) : lr.itemAmount(),
                            Set.of(),
                            coverage(ctx, l, receiver)));
        }
        boolean lowStock = ctx.facts().lowStock;
        Set<String> droppedGiftKeys = new HashSet<>();
        Map<Long, String> warehouseTypes = new HashMap<>();
        Map<Long, String> lineKeyByItem = new HashMap<>();
        keys.itemIds().forEach((k, v) -> lineKeyByItem.put(v, k));
        StockApi.ShipToDto shipTo = receiver == null
                ? null
                : new StockApi.ShipToDto(receiver.zip(), receiver.state(), receiver.country(), receiver.regionCode());
        for (Map.Entry<Long, List<StockApi.LockLine>> e : lockBySeller.entrySet()) {
            StockApi.SourceAndLockResult res;
            try {
                res = stock.sourceAndLock(new StockApi.SourceAndLockCommand(
                        parentOrderNo,
                        e.getKey(),
                        shipTo,
                        e.getValue(),
                        ctx.facts().pickupWarehouse()));
            } catch (StockShortageException ex) {
                // 主商品所有仓合计不足：转为交易错误码（details.lines 带各行可分配量，前端提示改数量），整单回滚
                throw new BizException(
                        TradeError.TRADE_STOCK_NOT_ENOUGH,
                        TradeError.TRADE_STOCK_NOT_ENOUGH.defaultMessage(),
                        ex.details());
            }
            lowStock |= res.lowStock();
            // 换仓检测：实际分配仓与计价分组仓不同 → 运费分摊、税（按发货地）、预计送达都可能变化，整单回滚让买家重新确认。
            // 赠品行的分组仓来自 GiftStep 的同形预演（主商品仓赠品不足时赠品已单独成组，#280），库存未变化时与实际分配一致；
            // CONFIRM 之后库存变化导致换仓时重新确认（调用方先 evictPreviews 清预演缓存，再按 CONFIRM 重算，#295）
            for (StockApi.AllocationView a : res.allocations()) {
                String lineKey = lineKeyByItem.get(a.itemId());
                SplitGroup g = ctx.groups().stream()
                        .filter(x -> x.lineKeys().contains(lineKey))
                        .findFirst()
                        .orElse(null);
                if (g != null
                        && g.warehouseId() != null
                        && a.warehouse() != null
                        && a.warehouse().id() != g.warehouseId()) {
                    throw new WarehouseChanged();
                }
                if (a.warehouse() != null && a.warehouse().type() != null) {
                    warehouseTypes.put(a.warehouse().id(), a.warehouse().type());
                }
            }
            // 只缺赠品：主商品已锁定，赠品“送完即止”——营销释放赠品份数，赠品行与其金额明细不落单（金额扣减见 OrderRows.withoutLines）。
            // 设计要求随后按去掉赠品后的行重算税：赠品计税基数是优惠后净额（原价 − 等额 GIFT_PROMO = 0，pricing-core TaxBases），
            // 去掉它不改变任何分组的计税基数，所以不重新调用税务引擎（#281）
            if (res.onlyGiftShort()) {
                for (StockApi.ShortageLine sl : res.giftShortages()) {
                    String key = lineKeyByItem.get(sl.itemId());
                    if (key != null) {
                        droppedGiftKeys.add(key);
                        promotion.dropGift(parentOrderNo, key);
                    }
                }
            }
        }
        return new StockOutcome(lowStock, droppedGiftKeys, warehouseTypes);
    }

    /** 送装一体的主商品行：只选有该服务方到仓提货能力的仓（04-库存“资格过滤”）；预演（SplitStep）带同一条件。 */
    private static StockApi.ServiceCoverageDto coverage(TradePriceContext ctx, PriceLine l, ReceiverSnapshot receiver) {
        ServiceType kind = ctx.facts().providerDelivery.get(l.lineKey());
        return kind == null || receiver == null ? null : new StockApi.ServiceCoverageDto(receiver.zip(), kind.name());
    }

    /**
     * 50 上门时段：把结算页的占用续期到 pay_deadline 并写入父单号（时段占用与付款时限同时到期）；同键同时段原地续期。
     * 与落单同一事务，时段已满抛 FUL_SLOT_FULL 整单回滚。返回服务行键 → 写入 order_item.service_appointment 的 JSON。
     */
    private Map<String, String> renewSlots(CheckoutSession s, String parentOrderNo, Instant payDeadline) {
        Map<String, String> out = new HashMap<>();
        for (CheckoutSession.SlotHold h : s.input().holds().values()) {
            ServiceAppointmentApi.SlotHoldView v = appointments.holdSlot(new ServiceAppointmentApi.HoldSlotCommand(
                    s.sid(), h.serviceLineKey(), s.userId(), h.slotId(), payDeadline, parentOrderNo));
            out.put(
                    h.serviceLineKey(),
                    TradeJson.write(new OrderSnapshots.ServiceAppointment(
                            v.holdNo(),
                            v.slotId(),
                            v.providerId(),
                            v.date(),
                            v.windowCode(),
                            v.start(),
                            v.end(),
                            v.timeZone())));
        }
        return out;
    }

    /**
     * 金额明细 order_amount_detail：计价结果的明细逐条落库（金额的唯一来源，退款按它拆分）。行级明细归到行所在子单、子单级（运费等）按分组；
     * 被放弃的赠品行不落；TAX 明细缺 sourceId 时记子单的税务计算 ID（税务 commit / reverse 用）。返回各子单的优惠（OrderCreated.discounts）。
     */
    private List<OrderCreated.AppliedDiscount> writeDetails(
            PriceResult r,
            String parentOrderNo,
            Keys keys,
            Set<String> droppedGiftKeys,
            Set<String> emptyGroups,
            LocalDateTime nowDb) {
        List<OrderCreated.AppliedDiscount> discounts = new ArrayList<>();
        // 明细 → 子单：行级明细按行所在分组定子单，子单级明细（运费、运费优惠、运费税、州规定费用）按明细自带的 groupKey
        for (AmountDetail d : r.details()) {
            if (d.lineKey() != null && droppedGiftKeys.contains(d.lineKey())) {
                continue;
            }
            String groupKey = d.lineKey() != null ? keys.groupByLine().get(d.lineKey()) : d.groupKey();
            String orderNo = emptyGroups.contains(groupKey)
                    ? null
                    : keys.orderNoByGroup().get(groupKey);
            if (orderNo == null) {
                continue;
            }
            AmountDetailRow row = new AmountDetailRow();
            row.id = ids.nextId();
            row.parentOrderNo = parentOrderNo;
            row.orderNo = orderNo;
            row.itemId = d.lineKey() == null ? null : keys.itemIds().get(d.lineKey());
            row.type = d.component().name();
            row.amount = d.amount().amount();
            row.currency = SiteContext.currencyCode();
            row.bearer = d.bearer();
            row.purpose = d.purpose();
            row.sourceType = d.sourceType();
            row.sourceId = d.component() == AmountComponent.TAX
                            && (d.sourceId() == null || d.sourceId().isBlank())
                    ? r.taxCalculationIds().getOrDefault(groupKey, "")
                    : d.sourceId();
            row.createdAt = nowDb;
            details.insert(row);
            // 负数明细即优惠（满减、券、赠品冲减、运费优惠），供营销按子单核销与通知展示
            if (d.amount().isNegative() && d.component() != AmountComponent.TAX) {
                discounts.add(new OrderCreated.AppliedDiscount(
                        orderNo, d.component().name(), d.sourceId(), d.amount().negate()));
            }
        }
        return discounts;
    }

    /** 品牌名（订单行产品快照）：取商品卡片，一次批量调用。 */
    private Map<Long, String> brands(TradePriceContext ctx) {
        List<Long> productIds = ctx.lines().stream()
                .map(PriceLine::productId)
                .filter(id -> id > 0)
                .distinct()
                .toList();
        Map<Long, String> out = new HashMap<>();
        if (!productIds.isEmpty()) {
            products.batchGetCards(productIds).forEach(c -> out.put(c.productId(), c.brandName()));
        }
        return out;
    }
}
