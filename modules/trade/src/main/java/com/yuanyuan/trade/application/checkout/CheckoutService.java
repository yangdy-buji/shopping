package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.cart.CartModel;
import com.yuanyuan.trade.application.cart.CartStores;
import com.yuanyuan.trade.application.order.RebuyReceiptService;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.domain.TradeKeys;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 结算会话（交易“服务接口”CheckoutApi；专题“结算页与购物车组件化协议”§3–§4）：createSession / getSession / applyActions；
 * 提交与付款风控、提交结果查询由 {@link CheckoutApplicationService}、{@link CheckoutPayments} 等编排。会话只存买家选择，每次计算按 CONFIRM 模式重算并签发新的 submitToken。
 *
 * <p>链路位置：购物车 → <b>结算会话（本类）</b> → 计价管线（CheckoutCalculator → PricingService，CONFIRM）→ 下单
 * （CheckoutApplicationService → OrderPlacementService，SUBMIT）→ 支付。
 *
 * <p>状态与并发：会话、最近一次结果、计价快照都在 Redis（{@link CheckoutStore}），不写数据库、不开事务，除风控计频外没有外部副作用
 * （不锁库存、不锁券）。写回用会话 version 做乐观锁：期望版本不一致抛 CHECKOUT_VERSION_CONFLICT（details.latest 为最新结果），
 * 前端按最新结果重放。每次重算签发新 submitToken 并删除旧 token 的快照，旧 token 随之不能提交。
 *
 * <p>Redis 键：trade:checkout:session:{sid} / result:{sid}（30 分钟，写回续期）、trade:submit_token:{token}（快照，10 分钟）、
 * trade:checkout:source:{sid}（1 天，会话过期后告诉前端回到购物车还是商品页）。
 */
@Service
class CheckoutService implements CheckoutApi {

    /** 会话过期后仍保留来源 1 天，供 CHECKOUT_SESSION_EXPIRED 的 details.source（前端按来源跳转）。 */
    private static final Duration SOURCE_TTL = Duration.ofDays(1);

    /** 一期未开放的操作：买赠 N 选 M（结算页不展示入口；收到直接 CHECKOUT_ACTION_UNSUPPORTED）。 */
    private static final Set<Class<?>> UNSUPPORTED = Set.of(CheckoutAction.SelectGift.class);

    private final CheckoutStore store;
    private final CheckoutCalculator calculator;
    private final CartStores carts;
    private final CheckoutApplicationService submitter;
    private final CheckoutPayments payments;
    private final CheckoutPaymentRisk paymentRisk;
    private final SubmitResultQuery results;
    private final RebuyReceiptService rebuys;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final CheckoutServices checkoutServices;
    private final SellerModes sellerModes;
    private final Map<Class<?>, CheckoutActionHandler<?>> handlers = new HashMap<>();

    CheckoutService(
            CheckoutStore store,
            CheckoutCalculator calculator,
            CartStores carts,
            CheckoutApplicationService submitter,
            CheckoutPayments payments,
            CheckoutPaymentRisk paymentRisk,
            SubmitResultQuery results,
            RebuyReceiptService rebuys,
            StringRedisTemplate redis,
            Clock clock,
            List<CheckoutActionHandler<?>> handlers,
            CheckoutServices checkoutServices,
            SellerModes sellerModes) {
        this.sellerModes = sellerModes;
        this.checkoutServices = checkoutServices;
        this.store = store;
        this.calculator = calculator;
        this.carts = carts;
        this.submitter = submitter;
        this.payments = payments;
        this.paymentRisk = paymentRisk;
        this.results = results;
        this.rebuys = rebuys;
        this.redis = redis;
        this.clock = clock;
        handlers.forEach(h -> this.handlers.put(h.actionType(), h));
    }

    // ---------------------------------------------------------------- 创建与刷新

    /** 会话来源解析的结果：结算行、订单级属性（购物车留言等）与卖家级属性。 */
    private record SessionSource(
            List<CheckoutSession.LineInput> lines,
            Map<String, String> orderAttrs,
            Map<String, Map<String, String>> sellerAttrs) {}

    /**
     * 从购物车勾选的行建结算行（行必须仍在购物车中），带上购物车级与卖家级属性。
     * 复制的是行快照：之后购物车再改数量、删除都不影响本会话；结算页改数量也不回写购物车（专题 09 §3）。
     */
    private SessionSource fromCart(CreateSessionCommand cmd) {
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        Map<String, String> orderAttrs = new LinkedHashMap<>();
        if (cmd.cartItemIds() == null || cmd.cartItemIds().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.checkoutItemsRequired"));
        }
        CartModel cart = carts.loadUser(cmd.userId());
        for (Long id : cmd.cartItemIds()) {
            CartModel.Line l = cart.lines.stream()
                    .filter(x -> x.cartItemId == id)
                    .findFirst()
                    .orElseThrow(() -> new BizException(TradeError.TRADE_CART_LINE_NOT_FOUND));
            lines.add(new CheckoutSession.LineInput(
                    l.lineKey,
                    l.offerId,
                    l.planId == 0 ? null : l.planId,
                    l.quantity,
                    l.serviceOfferIds,
                    l.extAttrs,
                    l.cartItemId));
        }
        cart.cartAttrs.forEach((k, v) -> orderAttrs.put(k, v));
        return new SessionSource(lines, orderAttrs, cart.sellerAttrs);
    }

    /**
     * 再次购买直接结算（phase1-closeout A12，iteration-4 #335）：原订单须属于本人且 REBUY 可用，取商品行按原数量、当前价建结算行
     * （键同立即购买），不可售的行由计价警告提示、买家可在结算页移除。
     */
    private SessionSource reorder(CreateSessionCommand cmd) {
        if (cmd.reorderNo() == null || cmd.reorderNo().isBlank()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.reorderNoRequired"));
        }
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        for (RebuyReceiptService.ReorderLine l : rebuys.reorderLines(cmd.userId(), cmd.reorderNo())) {
            String key = TradeKeys.buyNowLineKey(
                    l.offerId(), null, TradeKeys.serviceKey(l.optionalServices()), TradeKeys.attrKey(Map.of()));
            if (lines.stream().anyMatch(x -> x.lineKey().equals(key))) {
                continue;
            }
            lines.add(new CheckoutSession.LineInput(
                    key, l.offerId(), null, l.quantity(), l.optionalServices(), Map.of(), null));
        }
        if (lines.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.buyNowItemRequired"));
        }
        return new SessionSource(lines, new LinkedHashMap<>(), Map.of());
    }

    /** 立即购买：同一 offer + 方案 + 属性的重复行合并为一行；可带可选服务（迭代 6）。 */
    private SessionSource buyNow(CreateSessionCommand cmd) {
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        if (cmd.buyNowLines() == null || cmd.buyNowLines().isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.buyNowItemRequired"));
        }
        for (BuyNowLine b : cmd.buyNowLines()) {
            requireQuantity(b.quantity());
            List<Long> services = b.optionalServiceOfferIds() == null ? List.of() : b.optionalServiceOfferIds();
            String key = TradeKeys.buyNowLineKey(
                    b.offerId(), b.planId(), TradeKeys.serviceKey(services), TradeKeys.attrKey(b.extAttrs()));
            if (lines.stream().anyMatch(x -> x.lineKey().equals(key))) {
                continue;
            }
            lines.add(new CheckoutSession.LineInput(
                    key,
                    b.offerId(),
                    b.planId(),
                    b.quantity(),
                    services,
                    b.extAttrs() == null ? Map.of() : b.extAttrs(),
                    null));
        }
        return new SessionSource(lines, new LinkedHashMap<>(), Map.of());
    }

    /**
     * 创建结算会话：解析来源 → 选默认地址（显式地址需校验属于本人）→ 首次 CONFIRM 计价（含风控评估）→ 新建会话（version = 1）并保存结果与快照。
     * 新建用 expectedVersion = -1（键不存在才写），sid 为随机令牌，不会与已有会话冲突。
     */
    @Override
    public CheckoutResult createSession(CreateSessionCommand cmd) {
        submitter.requireInvited(cmd.userId());
        if (cmd.source() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.checkoutSourceRequired"));
        }
        SessionSource src = switch (cmd.source()) {
            case FROM_CART -> fromCart(cmd);
            case BUY_NOW -> buyNow(cmd);
            case REORDER -> reorder(cmd);
        };
        List<CheckoutSession.LineInput> lines = src.lines();
        Map<String, String> orderAttrs = src.orderAttrs();
        Map<String, Map<String, String>> sellerAttrs = src.sellerAttrs();
        Long addressId = cmd.addressId() != null ? cmd.addressId() : calculator.defaultAddress(cmd.userId());
        if (cmd.addressId() != null) {
            calculator.receiver(cmd.userId(), cmd.addressId()); // 校验地址属于本人
        }
        CheckoutSession.Input input = new CheckoutSession.Input(
                List.copyOf(lines), addressId, Map.of(), CouponMode.AUTO, List.of(), orderAttrs, Map.of());
        Instant now = clock.instant();
        String sid = Hashes.randomToken(16);
        CheckoutSession session = new CheckoutSession(
                sid,
                cmd.userId(),
                cmd.source(),
                null,
                1,
                input,
                null,
                cmd.deviceId(),
                now,
                now.plus(CheckoutStore.SESSION_TTL));
        CheckoutCalculator.Calculation calc =
                calculator.compute(session, input, PricingMode.CONFIRM, cmd.clientIp(), null, null, List.of(), 0, 1);
        TestGoods.requireNotMixed(calc.priced().context());
        sellerModes.requireNotMixed(calc.priced().context());
        // calc.input() 是计算后规范化的输入（例如数量被限购截断、配送方式按新分组继承），以它为会话的初始输入
        CheckoutSession.Input normalized = withSellerAttrs(calc, sellerAttrs);
        session = session.withInput(normalized, 1).withToken(calc.token(), now.plus(CheckoutStore.SESSION_TTL));
        if (!store.save(session, -1)) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        redis.opsForValue().set("trade:checkout:source:" + sid, cmd.source().name(), SOURCE_TTL);
        store.saveResult(sid, calc.result());
        store.saveSnapshot(calc.token(), calc.snapshot());
        return calc.result();
    }

    /** 子单参数：购物车里该卖家的 sellerAttrs 带入其分组。 */
    private static CheckoutSession.Input withSellerAttrs(
            CheckoutCalculator.Calculation calc, Map<String, Map<String, String>> sellerAttrs) {
        CheckoutSession.Input in = calc.input();
        if (sellerAttrs == null || sellerAttrs.isEmpty()) {
            return in;
        }
        Map<String, Map<String, String>> group = new LinkedHashMap<>(in.groupAttrs());
        for (CheckoutApi.SplitGroupView g : calc.result().groups()) {
            Map<String, String> attrs = sellerAttrs.get(String.valueOf(g.sellerId()));
            if (attrs != null && !attrs.isEmpty()) {
                group.put(g.groupKey(), Map.copyOf(attrs));
            }
        }
        return in.withAttrs(in.orderAttrs(), group);
    }

    /**
     * 刷新结算页：按会话输入与最新价格重算（不加版本）。复用上次快照中的税务结果（摘要一致时不调税务引擎）与风控结论（变更 #92），
     * 与上次结果比较生成 changes（运费、税、分组等变化提示）。
     */
    @Override
    public CheckoutResult getSession(long userId, String sid) {
        CheckoutSession s = owned(userId, sid);
        CheckoutResult previous = store.lastResult(sid);
        CheckoutSnapshot old = s.currentToken() == null ? null : store.snapshot(s.currentToken());
        CheckoutCalculator.Calculation calc = calculator.compute(
                s,
                s.input(),
                PricingMode.CONFIRM,
                null,
                reuse(old),
                previous,
                List.of(),
                0,
                s.version(),
                verdictOf(old));
        persist(s, calc, s.version(), s.version());
        return calc.result();
    }

    // ---------------------------------------------------------------- 操作列表

    /**
     * 执行一批类型化操作（专题 09 §4.3）：版本校验 → 逐个处理器在内存中生成新输入（任一失败整批作废，CHECKOUT_ACTION_INVALID 带下标）→
     * 按最大重算范围决定是否重算 → 版本 + 1 写回。
     *
     * <p>重算范围 {@link CheckoutActionHandler.RecalcScope}：只改留言等不影响金额的 SET_FIELD 为 NONE，直接复用上次结果、不重算、
     * 不换 submitToken（快照的版本同步 + 1，提交时版本比对仍能通过）；其余操作重算并签发新 token。
     */
    @Override
    public CheckoutResult applyActions(ApplyActionsCommand cmd) {
        CheckoutSession s = owned(cmd.userId(), cmd.sid());
        CheckoutResult last = store.lastResult(s.sid());
        if (cmd.expectVersion() != s.version()) {
            throw conflict(last);
        }
        if (cmd.actions() == null || cmd.actions().isEmpty()) {
            throw new BizException(
                    TradeError.CHECKOUT_ACTION_INVALID,
                    MessageText.variant(TradeError.CHECKOUT_ACTION_INVALID, "noChanges"));
        }
        CheckoutSession.Input input = s.input();
        List<CheckoutApi.PriceChange> notices = new ArrayList<>();
        CheckoutActionHandler.RecalcScope scope = CheckoutActionHandler.RecalcScope.NONE;
        CheckoutActionHandler.Context ctx = new CheckoutActionHandler.Context(s.userId(), last, s.sid());
        for (int i = 0; i < cmd.actions().size(); i++) {
            CheckoutAction a = cmd.actions().get(i);
            if (a == null || UNSUPPORTED.contains(a.getClass()) || !handlers.containsKey(a.getClass())) {
                throw new BizException(
                        TradeError.CHECKOUT_ACTION_UNSUPPORTED,
                        TradeError.CHECKOUT_ACTION_UNSUPPORTED.defaultMessage(),
                        Map.of("index", i, "type", a == null ? "" : a.type()));
            }
            try {
                CheckoutActionHandler.Outcome o = handle(handlers.get(a.getClass()), input, a, ctx);
                input = o.input();
                notices.addAll(o.notices());
                CheckoutActionHandler.RecalcScope sc = scope(handlers.get(a.getClass()), a);
                if (sc.ordinal() > scope.ordinal()) {
                    scope = sc;
                }
            } catch (CheckoutActionHandler.Invalid e) {
                // details.reason 为英文；reasonKey / reasonArgs 供接口层按 Locale 改写 reason（iteration-4 #294，不下发）
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("index", i);
                details.put("type", a.type());
                details.put("reason", e.getMessage());
                details.put("reasonKey", e.text().key());
                details.put("reasonArgs", e.text().args());
                throw new BizException(TradeError.CHECKOUT_ACTION_INVALID, e.text(), details);
            }
        }
        input = checkoutServices.normalize(s.input(), input);
        long next = s.version() + 1;
        if (scope == CheckoutActionHandler.RecalcScope.NONE && last != null) {
            CheckoutResult r = reuseResult(last, next, cmd.requestSeq(), s.currentToken());
            CheckoutSession updated = s.withInput(input, next)
                    .withToken(s.currentToken(), clock.instant().plus(CheckoutStore.SESSION_TTL));
            if (!store.save(updated, s.version())) {
                throw conflict(store.lastResult(s.sid()));
            }
            store.saveResult(s.sid(), r);
            CheckoutSnapshot snap = s.currentToken() == null ? null : store.snapshot(s.currentToken());
            if (snap != null) {
                store.saveSnapshot(s.currentToken(), snap.withVersion(next));
            }
            return r;
        }
        CheckoutSnapshot old = s.currentToken() == null ? null : store.snapshot(s.currentToken());
        CheckoutCalculator.Calculation calc = calculator.compute(
                s,
                input,
                PricingMode.CONFIRM,
                cmd.clientIp(),
                reuse(old),
                last,
                notices,
                cmd.requestSeq(),
                next,
                verdictOf(old));
        persist(s, calc, s.version(), next);
        return calc.result();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CheckoutActionHandler.Outcome handle(
            CheckoutActionHandler h, CheckoutSession.Input input, CheckoutAction a, CheckoutActionHandler.Context ctx) {
        return h.apply(input, a, ctx);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CheckoutActionHandler.RecalcScope scope(CheckoutActionHandler h, CheckoutAction a) {
        return h.scope(a);
    }

    /**
     * 写回一次计算：会话（版本比较）→ 删除旧 token 快照（旧 token 作废）→ 保存结果与新快照 → 续期。
     * 会话写回失败（并发修改）时什么都不改，抛版本冲突；之后的几步不是原子的，中途失败最多留下一份过期即清的快照。
     */
    private void persist(CheckoutSession s, CheckoutCalculator.Calculation calc, long expected, long next) {
        CheckoutSession updated = s.withInput(calc.input(), next)
                .withToken(calc.token(), clock.instant().plus(CheckoutStore.SESSION_TTL));
        if (!store.save(updated, expected)) {
            throw conflict(store.lastResult(s.sid()));
        }
        store.deleteSnapshot(s.currentToken());
        store.saveResult(s.sid(), calc.result());
        store.saveSnapshot(calc.token(), calc.snapshot());
        store.touch(s.sid());
    }

    /** 会话已有的风控结论（刷新与操作复用，不重复计频，变更 #92）。 */
    static String verdictOf(CheckoutSnapshot snap) {
        return snap == null ? null : snap.riskVerdict();
    }

    /** 上次快照里的税务摘要与结果，供本次计价在摘要一致时复用（不调外部税务引擎）。 */
    static TradePricingInput.TaxReuse reuse(CheckoutSnapshot snap) {
        return snap == null || snap.amounts().taxInputDigest() == null || snap.taxResult() == null
                ? null
                : new TradePricingInput.TaxReuse(snap.amounts().taxInputDigest(), snap.taxResult());
    }

    private static CheckoutResult reuseResult(CheckoutResult r, long version, long requestSeq, String token) {
        return new CheckoutResult(
                r.sid(),
                r.source(),
                version,
                r.expireAt(),
                token,
                r.addressId(),
                r.shipTo(),
                r.groups(),
                r.price(),
                r.couponOptions(),
                r.promoCodes(),
                r.warnings(),
                r.riskChallenge(),
                requestSeq,
                List.of(),
                r.allowedActions(),
                r.serviceOptions(),
                r.slotPickers(),
                r.pickup());
    }

    static BizException conflict(CheckoutResult latest) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (latest != null) {
            details.put("latest", latest);
        }
        return new BizException(
                TradeError.CHECKOUT_VERSION_CONFLICT, TradeError.CHECKOUT_VERSION_CONFLICT.defaultMessage(), details);
    }

    /** 读会话并校验属主；过期抛 CHECKOUT_SESSION_EXPIRED（details.source；已下单时另带 details.parentOrderNo）。 */
    CheckoutSession owned(long userId, String sid) {
        CheckoutSession s = sid == null ? null : store.load(sid);
        if (s == null) {
            String source = sid == null ? null : redis.opsForValue().get("trade:checkout:source:" + sid);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("source", source == null ? CheckoutSource.FROM_CART.name() : source);
            // 已提交成功的结算：带上父单号，前端转到支付结果页（手机跳支付 App 后浏览器可能重新加载结算页，cn-#140）
            String placed = sid == null ? null : store.placedParent(sid, userId);
            if (placed != null) {
                details.put("parentOrderNo", placed);
            }
            throw new BizException(
                    TradeError.CHECKOUT_SESSION_EXPIRED, TradeError.CHECKOUT_SESSION_EXPIRED.defaultMessage(), details);
        }
        if (s.userId() != userId) {
            throw new BizException(TradeError.CHECKOUT_SESSION_FORBIDDEN);
        }
        return s;
    }

    private static void requireQuantity(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.quantity"));
        }
    }

    // ---------------------------------------------------------------- 提交（编排在 CheckoutApplicationService，支付在
    // CheckoutPayments）

    @Override
    public SubmitOrderView submit(SubmitOrderCommand cmd) {
        return submitter.submit(cmd, () -> owned(cmd.userId(), cmd.sid()));
    }

    @Override
    public RiskTicketView checkPaymentRisk(CheckPaymentRiskCommand cmd) {
        return paymentRisk.checkPaymentRisk(cmd);
    }

    @Override
    public SubmitResultView getSubmitResult(long userId, String submitToken) {
        return results.getSubmitResult(userId, submitToken);
    }

    @Override
    public WalletOrderView createPayPalOrder(long userId, String sid, String submitToken) {
        if (marketplace(userId, sid)) {
            throw new BizException(com.yuanyuan.payment.api.PaymentError.PAY_CAPABILITY_UNSUPPORTED);
        }
        return payments.createPayPalOrder(owned(userId, sid), submitToken);
    }

    @Override
    public Optional<String> fulfillMode(long userId, String sid) {
        CheckoutSession s = sid == null ? null : store.load(sid);
        if (s == null || s.userId() != userId) {
            return Optional.empty();
        }
        CheckoutResult r = store.lastResult(sid);
        if (r == null
                || r.groups() == null
                || r.groups().stream().noneMatch(CheckoutApi.SplitGroupView::needsShipping)) {
            return Optional.empty();
        }
        return Optional.of(
                r.pickupSelected() ? CheckoutAction.SetFulfillMode.PICKUP : CheckoutAction.SetFulfillMode.DELIVERY);
    }

    @Override
    public boolean marketplace(long userId, String sid) {
        CheckoutResult r = store.lastResult(owned(userId, sid).sid());
        return r != null
                && r.groups() != null
                && r.groups().stream()
                        .map(CheckoutApi.SplitGroupView::sellerId)
                        .distinct()
                        .anyMatch(sellerModes::marketplace);
    }
}
