package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.trade.api.CheckoutAction;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.CouponMode;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.cart.CartModel;
import com.yuanyuan.trade.application.cart.CartStores;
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
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 结算会话（交易“服务接口”CheckoutApi；专题“结算页与购物车组件化协议”§3–§4）：createSession / getSession / applyActions；
 * 提交与付款风控、提交结果查询由 {@link CheckoutApplicationService} 编排。会话只存买家选择，每次计算按 CONFIRM 模式重算并签发新的 submitToken。
 */
@Service
class CheckoutService implements CheckoutApi {

    /** 会话过期后仍保留来源 1 天，供 CHECKOUT_SESSION_EXPIRED 的 details.source（前端按来源跳转）。 */
    private static final Duration SOURCE_TTL = Duration.ofDays(1);

    private static final Set<Class<?>> UNSUPPORTED =
            Set.of(CheckoutAction.SelectGift.class, CheckoutAction.ToggleService.class, CheckoutAction.HoldSlot.class);

    private final CheckoutStore store;
    private final CheckoutCalculator calculator;
    private final CartStores carts;
    private final CheckoutApplicationService submitter;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Map<Class<?>, CheckoutActionHandler<?>> handlers = new HashMap<>();

    CheckoutService(
            CheckoutStore store,
            CheckoutCalculator calculator,
            CartStores carts,
            CheckoutApplicationService submitter,
            StringRedisTemplate redis,
            Clock clock,
            List<CheckoutActionHandler<?>> handlers) {
        this.store = store;
        this.calculator = calculator;
        this.carts = carts;
        this.submitter = submitter;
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

    /** 从购物车勾选的行建结算行（行必须仍在购物车中），带上购物车级与卖家级属性。 */
    private SessionSource fromCart(CreateSessionCommand cmd) {
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        Map<String, String> orderAttrs = new LinkedHashMap<>();
        if (cmd.cartItemIds() == null || cmd.cartItemIds().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Select items to check out.");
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

    /** 立即购买：同一 offer + 方案 + 属性的重复行合并为一行；迭代 2 不支持附加服务。 */
    private SessionSource buyNow(CreateSessionCommand cmd) {
        List<CheckoutSession.LineInput> lines = new ArrayList<>();
        if (cmd.buyNowLines() == null || cmd.buyNowLines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Choose an item to buy.");
        }
        for (BuyNowLine b : cmd.buyNowLines()) {
            requireQuantity(b.quantity());
            if (b.optionalServiceOfferIds() != null
                    && !b.optionalServiceOfferIds().isEmpty()) {
                throw new BizException(TradeError.CHECKOUT_ACTION_UNSUPPORTED, "Add-on services aren't available yet.");
            }
            String key = TradeKeys.buyNowLineKey(b.offerId(), b.planId(), "", TradeKeys.attrKey(b.extAttrs()));
            if (lines.stream().anyMatch(x -> x.lineKey().equals(key))) {
                continue;
            }
            lines.add(new CheckoutSession.LineInput(
                    key, b.offerId(), b.planId(), b.quantity(), List.of(), Map.of(), null));
        }
        return new SessionSource(lines, new LinkedHashMap<>(), Map.of());
    }

    @Override
    public CheckoutResult createSession(CreateSessionCommand cmd) {
        if (cmd.source() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Checkout source is required.");
        }
        SessionSource src = switch (cmd.source()) {
            case FROM_CART -> fromCart(cmd);
            case BUY_NOW -> buyNow(cmd);
            case REORDER ->
                throw new BizException(
                        TradeError.CHECKOUT_ACTION_UNSUPPORTED, "Reorder from checkout isn't available yet.");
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

    @Override
    public CheckoutResult applyActions(ApplyActionsCommand cmd) {
        CheckoutSession s = owned(cmd.userId(), cmd.sid());
        CheckoutResult last = store.lastResult(s.sid());
        if (cmd.expectVersion() != s.version()) {
            throw conflict(last);
        }
        if (cmd.actions() == null || cmd.actions().isEmpty()) {
            throw new BizException(TradeError.CHECKOUT_ACTION_INVALID, "No changes to apply.");
        }
        CheckoutSession.Input input = s.input();
        List<CheckoutApi.PriceChange> notices = new ArrayList<>();
        CheckoutActionHandler.RecalcScope scope = CheckoutActionHandler.RecalcScope.NONE;
        CheckoutActionHandler.Context ctx = new CheckoutActionHandler.Context(s.userId(), last);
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
                throw new BizException(
                        TradeError.CHECKOUT_ACTION_INVALID,
                        e.getMessage(),
                        Map.of("index", i, "type", a.type(), "reason", e.getMessage()));
            }
        }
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
                r.allowedActions());
    }

    static BizException conflict(CheckoutResult latest) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (latest != null) {
            details.put("latest", latest);
        }
        return new BizException(
                TradeError.CHECKOUT_VERSION_CONFLICT, TradeError.CHECKOUT_VERSION_CONFLICT.defaultMessage(), details);
    }

    /** 读会话并校验属主；过期抛 CHECKOUT_SESSION_EXPIRED（details.source）。 */
    CheckoutSession owned(long userId, String sid) {
        CheckoutSession s = sid == null ? null : store.load(sid);
        if (s == null) {
            String source = sid == null ? null : redis.opsForValue().get("trade:checkout:source:" + sid);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("source", source == null ? CheckoutSource.FROM_CART.name() : source);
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
                    CommonError.COMMON_INVALID_ARGUMENT, "Quantity must be a whole number greater than 0.");
        }
    }

    // ---------------------------------------------------------------- 提交（编排在 CheckoutApplicationService）

    @Override
    public SubmitOrderView submit(SubmitOrderCommand cmd) {
        return submitter.submit(cmd, () -> owned(cmd.userId(), cmd.sid()));
    }

    @Override
    public RiskTicketView checkPaymentRisk(CheckPaymentRiskCommand cmd) {
        return submitter.checkPaymentRisk(cmd);
    }

    @Override
    public SubmitResultView getSubmitResult(long userId, String submitToken) {
        return submitter.getSubmitResult(userId, submitToken);
    }
}
