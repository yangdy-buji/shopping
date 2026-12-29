package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.trade.SubmitAborted;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderCommand;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.InviteOnlyApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * “下单即支付”编排（交易“提交订单 submit”“下单即支付”；专题“结算页与购物车组件化协议”§4.5、“废单与资源补偿”）。本方法不在事务内：
 * <ol>
 *   <li>幂等：同一 submitToken 已落单直接返回首次结果（支付状态按支付模块当前状态）；submitToken 原子置为处理中（防并发重复提交）</li>
 *   <li>校验 submitToken 属于会话当前版本；快照已过期按价格变化处理；每次提交重新调风控 assess（CHALLENGE 迭代 2 按稍后再试拒绝、BLOCK 拒绝）</li>
 *   <li>SUBMIT 模式重算并与快照、expectedPayAmount 比对：不一致返回 TRADE_PRICE_CHANGED（details.latest = 最新结果与新 submitToken，会话保留）；
 *       阻断类警告返回 TRADE_SUBMIT_BLOCKED</li>
 *   <li>{@link OrderPlacementService#place} 同一本地事务预占资源并落单（失败整体回滚、记废单并发 SubmitAborted）</li>
 *   <li>事务提交后交 {@link CheckoutPayments}：签发 PayableToken → 支付 startPayment → preparePaymentMethod → {@link CheckoutPaymentRisk} 签发 RiskTicket → confirmPayment
 *       （按 PaymentApi 契约的顺序，变更 #87）；支付失败不影响订单，订单停在待支付，可在 pay_deadline 前重新支付</li>
 * </ol>
 *
 * <p>链路位置：购物车 → 结算会话（CheckoutService）→ 计价管线 → <b>下单（本类编排 + OrderPlacementService 落单）→ 支付</b>。
 *
 * <p>事务边界：只有落单（place）与废单记录（abort）、支付单号回写、风控身份回写（后两者在支付类里）各自是独立的短事务；SUBMIT 重算、外部支付调用都在事务外，
 * 避免长事务持有库存行锁。落单事务提交之后才调支付——“先收钱再发货”由支付成功事件推进订单（OrderPaymentListener）保证，
 * 支付中途失败只是订单停在待支付，到期由超时关单释放资源（专题 10 §2；08-超时与定时任务）。
 *
 * <p>幂等（三层）：① parent_order.uk_submit_token 唯一键——同一 token 已落单直接 {@link SubmitResultQuery#replay}；② Redis 处理中标记
 * trade:submit_token:{token}:processing（SETNX，2 分钟 TTL）——并发重复提交返回 TRADE_SUBMIT_IN_PROGRESS；③ submitToken 必须等于
 * 会话 currentToken 且会话版本一致——旧页面、旧价格不能提交。处理中标记无论成败都在 finally 清除，失败后同一 token 可重试。
 */
@Service
public class CheckoutApplicationService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutApplicationService.class);

    /** 零元单每账号每业务日上限（sys_config，可热调；≤ 0 表示不限，变更 iteration-5 #781）。 */
    static final String ZERO_PAY_DAILY_LIMIT = "trade.zero-pay.daily-limit";

    static final int ZERO_PAY_DAILY_LIMIT_DEFAULT = 3;

    private final CheckoutStore store;
    private final CheckoutCalculator calculator;
    private final OrderPlacementService placement;
    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final RiskApi risk;
    private final OrderNumbers orderNumbers;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;
    private final com.yuanyuan.common.config.SysConfig config;
    private final CheckoutPayments payments;
    private final SubmitResultQuery results;
    private final InviteOnlyApi inviteOnly;
    private final SellerModes sellerModes;

    CheckoutApplicationService(
            CheckoutStore store,
            CheckoutCalculator calculator,
            OrderPlacementService placement,
            OrderLines orders,
            TradeSqlMapper sql,
            RiskApi risk,
            OrderNumbers orderNumbers,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions,
            com.yuanyuan.common.config.SysConfig config,
            CheckoutPayments payments,
            SubmitResultQuery results,
            InviteOnlyApi inviteOnly,
            SellerModes sellerModes) {
        this.sellerModes = sellerModes;
        this.inviteOnly = inviteOnly;
        this.store = store;
        this.calculator = calculator;
        this.placement = placement;
        this.orders = orders;
        this.sql = sql;
        this.risk = risk;
        this.orderNumbers = orderNumbers;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.extDefinitions = extDefinitions;
        this.extensions = extensions;
        this.config = config;
        this.payments = payments;
        this.results = results;
    }

    /**
     * 提交订单并发起支付。
     *
     * <p>前置：会话存在且属于本人（{@code session} 供应方负责校验，过期抛 CHECKOUT_SESSION_EXPIRED）、expectVersion 与 submitToken 有效。
     * 副作用：成功时落单（父单、子单、行、金额明细、资源预占、OrderCreated）、删除会话与快照、发起支付；失败时写废单记录
     * （submit_saga = COMPENSATED）并发 SubmitAborted。价格变化时会话被更新为最新结果与新 token（买家确认后用新 token 重提）。
     */
    public SubmitOrderView submit(SubmitOrderCommand cmd, Supplier<CheckoutSession> session) {
        if (cmd.submitToken() == null || cmd.submitToken().isBlank()) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        // 幂等①：已按此 token 落单（网络重试、双击）→ 返回首次结果，不再重算与重复扣款
        ParentOrderRow existing = orders.parentByToken(cmd.submitToken());
        if (existing != null) {
            if (existing.userId != cmd.userId()) {
                throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
            }
            return results.replay(existing);
        }
        requireInvited(cmd.userId());
        CheckoutSession s = session.get();
        if (cmd.expectVersion() != s.version()) {
            throw CheckoutService.conflict(store.lastResult(s.sid()));
        }
        if (!cmd.submitToken().equals(s.currentToken())) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        // 幂等②：并发的同 token 请求只放行一个；落单成功后数据库唯一键兜底
        if (!store.markProcessing(cmd.submitToken())) {
            throw new BizException(TradeError.TRADE_SUBMIT_IN_PROGRESS);
        }
        // 父单号在重算前生成：废单记录与 SubmitAborted 也需要它；在事务外占号
        String parentOrderNo = orderNumbers.nextParentOrderNo();
        OrderPlacementService.Attempt attempt = new OrderPlacementService.Attempt();
        OrderPlacementService.Placed placed;
        boolean captchaVerified;
        try {
            CheckoutCalculator.Calculation calc = verifySubmit(s, cmd, parentOrderNo, attempt);
            // 走到这里时 CHALLENGE 已经带令牌通过（challengePassed），令牌转给支付视为已校验
            captchaVerified =
                    RiskApi.RiskVerdict.CHALLENGE.name().equals(calc.snapshot().riskVerdict());
            placed = placeOrAbort(s, cmd, calc, parentOrderNo, attempt);
        } finally {
            store.clearProcessing(cmd.submitToken());
        }
        // 落单事务已提交：会话完成使命，记下父单号并删除（之后同 token 重试走幂等①）；支付在事务外编排
        store.complete(s.sid(), cmd.submitToken(), s.userId(), parentOrderNo);
        return pay(placed, s.userId(), cmd, captchaVerified);
    }

    /** 邀约内测（cn-#108）：没受邀的账号不能进结算与提交。已落单的订单不受影响，仍可付款、取消与售后。 */
    void requireInvited(long userId) {
        if (!inviteOnly.canOrder(userId)) {
            throw new BizException(TradeError.TRADE_INVITE_ONLY);
        }
    }

    private void requireLineAttrs(
            CheckoutSession s,
            SubmitOrderCommand cmd,
            CheckoutCalculator.Calculation calc,
            String parentOrderNo,
            OrderPlacementService.Attempt attempt) {
        var defs = extDefinitions.all();
        var facts = com.yuanyuan.trade.domain.TradePriceContext.trade(
                        calc.priced().context())
                .facts()
                .offers;
        for (CheckoutSession.LineInput l : calc.input().lines()) {
            var o = facts.get(l.offerId());
            if (o == null) {
                continue;
            }
            var rejected = extensions.all(
                    com.yuanyuan.trade.domain.ext.OrderSubmitCheckExt.class,
                    com.yuanyuan.trade.domain.LineAttrs.context(o, l.extAttrs()),
                    x -> x.check(defs, o, l.extAttrs()));
            if (!rejected.isEmpty()) {
                abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
                throw new BizException(rejected.getFirst());
            }
        }
    }

    /**
     * SUBMIT 重算并校验（不通过时记废单并抛出）：计价阻断、风控 BLOCK / CHALLENGE、应付与快照或客户端预期不一致（TRADE_PRICE_CHANGED 带最新结果并换新 token）、
     * 阻断类警告。返回本次 SUBMIT 计算，供落单使用。
     */
    private CheckoutCalculator.Calculation verifySubmit(
            CheckoutSession s, SubmitOrderCommand cmd, String parentOrderNo, OrderPlacementService.Attempt attempt) {
        CheckoutSnapshot snapshot = store.snapshot(cmd.submitToken());
        CheckoutApi.CheckoutResult previous = store.lastResult(s.sid());
        CheckoutCalculator.Calculation calc;
        try {
            calc = calculator.compute(
                    s,
                    s.input(),
                    PricingMode.SUBMIT,
                    cmd.clientIp(),
                    CheckoutService.reuse(snapshot),
                    previous,
                    List.of(),
                    0,
                    s.version());
        } catch (BizException e) {
            // SUBMIT 遇阻断类警告（计价 SUMMARY 步骤）：废单
            abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
            throw e;
        }
        // 扩展属性复核（OrderSubmitCheckExt，专题“模型扩展与打标”§7）：必选缺失或非法阻断；定义已废弃的非必选参数落单时丢弃
        requireLineAttrs(s, cmd, calc, parentOrderNo, attempt);
        // 建会话时已拦混单；会话建好后换规格、商品被打上测试标或商家改了合作模式，在这里兜住
        try {
            TestGoods.requireNotMixed(calc.priced().context());
            sellerModes.requireNotMixed(calc.priced().context());
        } catch (BizException e) {
            abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
            throw e;
        }
        // 确认后、提交前定义才被废弃：参数在这次被丢弃，买家还不知道。退回确认页带 changes 提示，新结果已移除该参数，再提交不会再拦（变更 iteration-5 #488）
        if (calc.result().changes().stream().anyMatch(c -> CheckoutCalculator.EXT_ATTR_DROPPED.equals(c.code()))) {
            persistLatest(s, calc);
            abort(parentOrderNo, s, cmd.submitToken(), "PRICE_CHANGED", attempt);
            throw priceChanged(calc.result(), List.of(CheckoutCalculator.EXT_ATTR_DROPPED));
        }
        // 风控（每次提交重新判定）：迭代 2 CHALLENGE 按“稍后再试”拒绝，BLOCK 拒绝（变更 iteration-2 #72）
        String verdict = calc.snapshot().riskVerdict();
        if (RiskApi.RiskVerdict.BLOCK.name().equals(verdict)) {
            abort(parentOrderNo, s, cmd.submitToken(), "RISK_BLOCKED", attempt);
            throw new BizException(UserError.RISK_BLOCKED);
        }
        if (RiskApi.RiskVerdict.CHALLENGE.name().equals(verdict) && !challengePassed(s, cmd)) {
            // 挑战与拒绝分开记，报表能区分（iteration-4 #285；submit_saga.abort_reason 为字符串，新增取值前向兼容）
            abort(parentOrderNo, s, cmd.submitToken(), ABORT_RISK_CHALLENGE, attempt);
            throw challengeRequired();
        }
        // 价格比对：与本 token 的 CONFIRM 快照比较买家看得到的每一项价格（PriceSnapshot.sameBuyerVisible：行集合、各行单价、
        // 商品金额、优惠、运费、运费优惠、税、州规定费用、应付），并与前端展示的 expectedPayAmount 比较；不一致不静默改价，
        // 返回 TRADE_PRICE_CHANGED（附最新结果、变化原因与新 token），买家确认后重提（06-交易“提交订单”第 2 步；专题 04 §4.2）。
        // 应付总额不变但构成变了（如单价升、优惠等额增加）也要买家重新确认（主流做法，iteration-4 #285）；只换了价格版本号或活动版本摘要、
        // 金额都没变时买家看不到差别，照常落单。快照过期（10 分钟）也按价格变化处理，原因 SNAPSHOT_EXPIRED
        Money pay = calc.snapshot().payAmount();
        boolean changed = snapshot == null
                || !snapshot.amounts().sameBuyerVisible(calc.snapshot().amounts())
                || (cmd.expectedPayAmount() != null && cmd.expectedPayAmount().compareTo(pay) != 0);
        if (changed) {
            persistLatest(s, calc);
            abort(parentOrderNo, s, cmd.submitToken(), "PRICE_CHANGED", attempt);
            throw priceChanged(calc.result(), changeReasons(snapshot, calc));
        }
        // 自提须同意“逾期未取不退款”（cn-#144）：前端已拦，这里防止绕过页面或旧版小程序漏传
        if (calc.input().activePickup() != null
                && (cmd.acceptedTermsVersions() == null
                        || !cmd.acceptedTermsVersions().contains(com.yuanyuan.trade.api.CheckoutApi.PICKUP_TERMS))) {
            abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
            throw new BizException(TradeError.TRADE_PICKUP_TERMS_REQUIRED);
        }
        // 计价内的阻断警告已由 SUMMARY 步骤抛出（上面的 catch）；这里拦的是结算页补充的阻断警告（CheckoutViews：ADDRESS_REQUIRED、
        // RISK_*），它们不经计价流水线。ADDRESS_REQUIRED 单独映射错误码，前端引导选地址
        PriceWarning blocking =
                PriceWarnings.firstBlocking(calc.result().warnings()).orElse(null);
        if (blocking != null) {
            abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
            if (PriceWarnings.ADDRESS_REQUIRED.equals(blocking.code())) {
                throw new BizException(TradeError.TRADE_ADDRESS_REQUIRED);
            }
            throw new BizException(
                    TradeError.TRADE_SUBMIT_BLOCKED,
                    TradeError.TRADE_SUBMIT_BLOCKED.defaultMessage(),
                    PriceWarnings.blockedDetails(blocking));
        }
        // 零元单（应付为 0，如补偿券抵扣全部商品且免运费）每账号每业务日上限：超限不落单（变更 iteration-5 #781）
        if (pay != null && pay.isZero() && zeroPayLimitReached(s.userId())) {
            abort(parentOrderNo, s, cmd.submitToken(), "VALIDATION", attempt);
            throw new BizException(TradeError.TRADE_ZERO_PAY_DAILY_LIMIT);
        }
        return calc;
    }

    /**
     * 本站点业务日该账号已有的零元单（应付为 0 且未在待支付时关闭）是否已达上限。先数后落单不加锁：
     * 并发提交可能多出一两单，作为软上限接受（与限购的强一致计数不同）。
     */
    boolean zeroPayLimitReached(long userId) {
        int limit = config.getInt(ZERO_PAY_DAILY_LIMIT, ZERO_PAY_DAILY_LIMIT_DEFAULT);
        if (limit <= 0) {
            return false;
        }
        LocalDateTime since = LocalDateTime.ofInstant(
                clock.instant()
                        .atZone(OrderSnapshotFactory.BUSINESS_ZONE)
                        .toLocalDate()
                        .atStartOfDay(OrderSnapshotFactory.BUSINESS_ZONE)
                        .toInstant(),
                ZoneOffset.UTC);
        return sql.countZeroPayOrdersSince(userId, since) >= limit;
    }

    /** 风控 CHALLENGE 的废单原因（与 BLOCK 的 RISK_BLOCKED 区分；SubmitAborted.reason 取值追加，iteration-4 #285）。 */
    static final String ABORT_RISK_CHALLENGE = "RISK_CHALLENGE";

    /**
     * 提交时的人机验证（变更 iteration-4 #300）：人机验证启用且带令牌、经 RiskApi.verifyChallenge 通过即放行本次提交；
     * 未启用时恒不通过（按“稍后再试”拒绝，iteration-2 #72）。令牌一次性，通过后同一令牌转给支付视为已校验（支付不调用户，#65）。
     */
    private boolean challengePassed(CheckoutSession s, SubmitOrderCommand cmd) {
        return cmd.captchaToken() != null
                && !cmd.captchaToken().isBlank()
                && risk.verifyChallenge("CHK:" + s.sid(), cmd.captchaToken(), cmd.clientIp());
    }

    /** 启用人机验证时带上 challengeProvider，前端渲染挑战后带令牌重提；未启用时与迭代 2 相同。 */
    private BizException challengeRequired() {
        String provider = risk.challengeConfig().provider();
        return provider == null
                ? new BizException(UserError.RISK_CHALLENGE_REQUIRED)
                : new BizException(
                        UserError.RISK_CHALLENGE_REQUIRED,
                        UserError.RISK_CHALLENGE_REQUIRED.defaultMessage(),
                        Map.of("challengeProvider", provider));
    }

    /** 价格变化原因：快照过期为 SNAPSHOT_EXPIRED；否则取 PriceSnapshot.changesTo，为空（如只有行单价对调）时记 PRICE_CHANGED。 */
    static List<String> changeReasons(CheckoutSnapshot snapshot, CheckoutCalculator.Calculation calc) {
        if (snapshot == null) {
            return List.of("SNAPSHOT_EXPIRED");
        }
        List<String> reasons = snapshot.amounts().changesTo(calc.snapshot().amounts()).stream()
                .map(Enum::name)
                .toList();
        return reasons.isEmpty() ? List.of(PriceSnapshot.ChangeReason.PRICE_CHANGED.name()) : reasons;
    }

    /** 落单（同一本地事务预占资源并写单）；预占换仓按价格变化处理，其余失败按原因记废单后原样抛出。 */
    private OrderPlacementService.Placed placeOrAbort(
            CheckoutSession s,
            SubmitOrderCommand cmd,
            CheckoutCalculator.Calculation calc,
            String parentOrderNo,
            OrderPlacementService.Attempt attempt) {
        try {
            return placement.place(s, calc, parentOrderNo, cmd.submitToken(), cmd.anonId(), attempt);
        } catch (OrderPlacementService.WarehouseChanged e) {
            // 实际预占的发货仓与预拆单不同（库存在 CONFIRM 后变化）：事务已回滚、资源已释放（限购与配额的 Redis 计数由 afterCompletion
            // 同步扣回，营销锁与库存预占随事务回滚）。先清库存的选仓预演缓存（#295），再按当前库存重算：
            // 只换了仓、买家看得到的金额与预计送达都不变 → 用重算结果直接落单（设计“仓库变化但金额不变直接落单”，iteration-2 #86 → iteration-4 #330）；
            // 金额、运费、税或预计送达有变化 → 回滚并让买家重新确认（TRADE_PRICE_CHANGED，GROUP_CHANGED / DELIVERY_CHANGED）。
            // 重算复用本次提交刚得到的风控结论，不再调一次风控（#282）
            placement.evictPreviews(calc);
            CheckoutCalculator.Calculation resubmit = resubmitIfUnchanged(s, cmd, calc);
            if (resubmit != null) {
                try {
                    return placement.place(s, resubmit, parentOrderNo, cmd.submitToken(), cmd.anonId(), attempt);
                } catch (OrderPlacementService.WarehouseChanged again) {
                    // 重算后仍换仓（库存持续变化）：不再重试，按重新确认处理
                    placement.evictPreviews(resubmit);
                } catch (BizException be) {
                    abort(parentOrderNo, s, cmd.submitToken(), abortReason(be), attempt);
                    throw be;
                } catch (RuntimeException re) {
                    abort(parentOrderNo, s, cmd.submitToken(), "TX_ROLLBACK", attempt);
                    throw re;
                }
            }
            CheckoutCalculator.Calculation fresh = calculator.compute(
                    s,
                    s.input(),
                    PricingMode.CONFIRM,
                    cmd.clientIp(),
                    null,
                    calc.result(),
                    List.of(CheckoutApi.PriceChange.keyed(
                            "GROUP_CHANGED", null, MessageText.of("price.change.GROUP_CHANGED"), null)),
                    0,
                    s.version(),
                    calc.snapshot().riskVerdict());
            persistLatest(s, fresh);
            abort(parentOrderNo, s, cmd.submitToken(), "PRICE_CHANGED", attempt);
            throw priceChanged(fresh.result(), List.of("GROUP_CHANGED"));
        } catch (BizException e) {
            abort(parentOrderNo, s, cmd.submitToken(), abortReason(e), attempt);
            throw e;
        } catch (RuntimeException e) {
            abort(parentOrderNo, s, cmd.submitToken(), "TX_ROLLBACK", attempt);
            throw e;
        }
    }

    /**
     * 换仓后按当前库存重算 SUBMIT（复用本次风控结论与税务复用），与买家确认时看到的结果比对（iteration-4 #330）：
     * 买家可见金额（{@link PriceSnapshot#sameBuyerVisible}：行、单价、商品金额、优惠、运费、运费优惠、税、州规定费用、应付）
     * 与 CONFIRM 快照一致、应付等于客户端 expectedPayAmount、各行预计送达窗口不变、且无阻断警告时返回重算结果供直接落单；否则返回 null。
     * 重算本身失败（阻断、风控等）也返回 null，由调用方按重新确认处理。
     */
    private CheckoutCalculator.Calculation resubmitIfUnchanged(
            CheckoutSession s, SubmitOrderCommand cmd, CheckoutCalculator.Calculation first) {
        CheckoutSnapshot confirmed = store.snapshot(cmd.submitToken());
        if (confirmed == null) {
            return null;
        }
        CheckoutCalculator.Calculation again;
        try {
            again = calculator.compute(
                    s,
                    s.input(),
                    PricingMode.SUBMIT,
                    cmd.clientIp(),
                    CheckoutService.reuse(confirmed),
                    first.result(),
                    List.of(),
                    0,
                    s.version(),
                    first.snapshot().riskVerdict());
        } catch (BizException e) {
            return null;
        }
        boolean same = confirmed.amounts().sameBuyerVisible(again.snapshot().amounts())
                && (cmd.expectedPayAmount() == null
                        || cmd.expectedPayAmount().compareTo(again.snapshot().payAmount()) == 0)
                && sameDelivery(first.result(), again.result())
                && PriceWarnings.firstBlocking(again.result().warnings()).isEmpty();
        return same ? again : null;
    }

    /**
     * 各行预计送达窗口（最早 / 最晚日期）是否一致：按 lineKey 比较所在分组的 deliveryEstimate；行集合不同或任一行窗口变化即为不一致。
     * 只比日期，不比分组键、发货仓与 beforeCutoff（买家看不到仓，截单时刻提示不影响承诺）。
     */
    static boolean sameDelivery(CheckoutApi.CheckoutResult before, CheckoutApi.CheckoutResult after) {
        return deliveryByLine(before).equals(deliveryByLine(after));
    }

    private static Map<String, List<java.time.LocalDate>> deliveryByLine(CheckoutApi.CheckoutResult r) {
        Map<String, List<java.time.LocalDate>> out = new java.util.HashMap<>();
        if (r == null || r.groups() == null) {
            return out;
        }
        for (CheckoutApi.SplitGroupView g : r.groups()) {
            CheckoutApi.DeliveryEstimateView d = g.deliveryEstimate();
            List<java.time.LocalDate> window =
                    d == null ? java.util.Arrays.asList(null, null) : java.util.Arrays.asList(d.earliest(), d.latest());
            if (g.lines() != null) {
                for (CheckoutApi.CheckoutLineView l : g.lines()) {
                    out.put(l.lineKey(), window);
                }
            }
        }
        return out;
    }

    /** 价格变化时把最新计算写回会话（版本不变，只换 token），旧 token 快照删除；会话已被并发修改则放弃写回（买家刷新即可）。 */
    private void persistLatest(CheckoutSession s, CheckoutCalculator.Calculation calc) {
        CheckoutSession updated = s.withInput(calc.input(), s.version())
                .withToken(calc.token(), clock.instant().plus(CheckoutStore.SESSION_TTL));
        if (store.save(updated, s.version())) {
            store.saveResult(s.sid(), calc.result());
            store.saveSnapshot(calc.token(), calc.snapshot());
            store.deleteSnapshot(s.currentToken());
        }
    }

    private static BizException priceChanged(CheckoutApi.CheckoutResult latest, List<String> reasons) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("latest", latest);
        details.put("reasons", reasons);
        details.put("submitToken", latest.submitToken());
        return new BizException(
                TradeError.TRADE_PRICE_CHANGED, TradeError.TRADE_PRICE_CHANGED.defaultMessage(), details);
    }

    /** 落单失败的异常 → 废单原因（submit_saga.abort_reason / SubmitAborted.reason）：库存、营销、校验类（限购 / 待付款配额），其余按事务回滚。 */
    static String abortReason(BizException e) {
        String code = e.code();
        if (code.startsWith("INV_") || TradeError.TRADE_STOCK_NOT_ENOUGH.name().equals(code)) {
            return "STOCK_SHORT";
        }
        if (code.startsWith("PROMO_")) {
            return "PROMO_LOCK_FAILED";
        }
        if (TradeError.TRADE_LIMIT_EXCEEDED.name().equals(code)
                || TradeError.TRADE_UNPAID_QUOTA_EXCEEDED.name().equals(code)) {
            return "VALIDATION";
        }
        return "TX_ROLLBACK";
    }

    /** 废单：落单事务已回滚（或未开始），记提交记录（getSubmitResult 返回 ABORTED）并发 SubmitAborted（一期供报表与二期映射）。 */
    private void abort(
            String parentOrderNo,
            CheckoutSession s,
            String token,
            String reason,
            OrderPlacementService.Attempt attempt) {
        try {
            tx.executeWithoutResult(st -> {
                LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
                if (sql.insertSaga(parentOrderNo, token, s.userId(), reason, "COMPENSATED", now) > 0) {
                    events.publishEvent(new SubmitAborted(
                            UUID.randomUUID().toString(),
                            parentOrderNo,
                            clock.instant(),
                            s.userId(),
                            reason,
                            List.copyOf(attempt.resources),
                            BizCoded.NONE));
                }
            });
        } catch (RuntimeException e) {
            log.warn("record submit abort failed: parent={}, reason={}", parentOrderNo, reason, e);
        }
    }

    private SubmitOrderView pay(
            OrderPlacementService.Placed placed, long userId, SubmitOrderCommand cmd, boolean captchaVerified) {
        return payments.pay(new CheckoutPayments.PayRequest(
                placed.parentOrderNo(),
                placed.orderNos(),
                placed.payAmount(),
                placed.payDeadline(),
                userId,
                cmd.paymentMethod(),
                cmd.captchaToken(),
                placed.parentOrderNo() + ":" + cmd.submitToken(),
                cmd.clientIp(),
                cmd.sessionId(),
                cmd.deviceId(),
                captchaVerified));
    }
}
