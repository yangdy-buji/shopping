package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.log.BizLogContext;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.SubmitAborted;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.CheckPaymentRiskCommand;
import com.yuanyuan.trade.api.CheckoutApi.RiskTicketView;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderCommand;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView;
import com.yuanyuan.trade.api.CheckoutApi.SubmitResultView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.order.OrderBizCodeService;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradeKeys;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import tools.jackson.core.type.TypeReference;

/**
 * “下单即支付”编排（交易“提交订单 submit”“下单即支付”；专题“结算页与购物车组件化协议”§4.5、“废单与资源补偿”）。本方法不在事务内：
 * <ol>
 *   <li>幂等：同一 submitToken 已落单直接返回首次结果（支付状态按支付模块当前状态）；submitToken 原子置为处理中（防并发重复提交）</li>
 *   <li>校验 submitToken 属于会话当前版本；快照已过期按价格变化处理；每次提交重新调风控 assess（CHALLENGE 迭代 2 按稍后再试拒绝、BLOCK 拒绝）</li>
 *   <li>SUBMIT 模式重算并与快照、expectedPayAmount 比对：不一致返回 TRADE_PRICE_CHANGED（details.latest = 最新结果与新 submitToken，会话保留）；
 *       阻断类警告返回 TRADE_SUBMIT_BLOCKED</li>
 *   <li>{@link OrderPlacementService#place} 同一本地事务预占资源并落单（失败整体回滚、记废单并发 SubmitAborted）</li>
 *   <li>事务提交后：签发 PayableToken → 支付 startPayment → preparePaymentMethod → 本服务 checkPaymentRisk 签发 RiskTicket → confirmPayment
 *       （按 PaymentApi 契约的顺序，变更 #87）；支付失败不影响订单，订单停在待支付，可在 pay_deadline 前重新支付</li>
 * </ol>
 *
 * <p>链路位置：购物车 → 结算会话（CheckoutService）→ 计价管线 → <b>下单（本类编排 + OrderPlacementService 落单）→ 支付</b>。
 *
 * <p>事务边界：只有落单（place）与废单记录（abort）、支付单号回写、风控身份回写各自是独立的短事务；SUBMIT 重算、外部支付调用都在事务外，
 * 避免长事务持有库存行锁。落单事务提交之后才调支付——“先收钱再发货”由支付成功事件推进订单（OrderPaymentListener）保证，
 * 支付中途失败只是订单停在待支付，到期由超时关单释放资源（专题 10 §2；08-超时与定时任务）。
 *
 * <p>幂等（三层）：① parent_order.uk_submit_token 唯一键——同一 token 已落单直接 {@link #replay}；② Redis 处理中标记
 * trade:submit_token:{token}:processing（SETNX，2 分钟 TTL）——并发重复提交返回 TRADE_SUBMIT_IN_PROGRESS；③ submitToken 必须等于
 * 会话 currentToken 且会话版本一致——旧页面、旧价格不能提交。处理中标记无论成败都在 finally 清除，失败后同一 token 可重试。
 */
@Service
public class CheckoutApplicationService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutApplicationService.class);
    static final Duration RISK_TICKET_TTL = Duration.ofMinutes(5);

    private final CheckoutStore store;
    private final CheckoutCalculator calculator;
    private final OrderPlacementService placement;
    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final PaymentApi payment;
    private final RiskApi risk;
    private final PromotionCalcApi promotion;
    private final PurchaseLimitService limits;
    private final PayTokenSigner signer;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;
    private final com.yuanyuan.common.config.SysConfig config;
    private final OrderBizCodeService bizCodes;

    /** 零元单每账号每业务日上限（sys_config，可热调；≤ 0 表示不限，变更 iteration-5 #781）。 */
    static final String ZERO_PAY_DAILY_LIMIT = "trade.zero-pay.daily-limit";

    static final int ZERO_PAY_DAILY_LIMIT_DEFAULT = 3;

    CheckoutApplicationService(
            CheckoutStore store,
            CheckoutCalculator calculator,
            OrderPlacementService placement,
            OrderLines orders,
            TradeSqlMapper sql,
            PaymentApi payment,
            RiskApi risk,
            PromotionCalcApi promotion,
            PurchaseLimitService limits,
            PayTokenSigner signer,
            IdGenerator ids,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions,
            com.yuanyuan.common.config.SysConfig config,
            OrderBizCodeService bizCodes) {
        this.config = config;
        this.bizCodes = bizCodes;
        this.extDefinitions = extDefinitions;
        this.extensions = extensions;
        this.store = store;
        this.calculator = calculator;
        this.placement = placement;
        this.orders = orders;
        this.sql = sql;
        this.payment = payment;
        this.risk = risk;
        this.promotion = promotion;
        this.limits = limits;
        this.signer = signer;
        this.ids = ids;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 提交并支付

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
            return replay(existing);
        }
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
        // 父单号在重算前生成：废单记录与 SubmitAborted 也需要它；订单号嵌入 user_id 基因（为二期按用户分库预留）
        String parentOrderNo = TradeKeys.parentOrderNo(ids.nextId(), s.userId());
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
        // 落单事务已提交：会话完成使命，删除（之后同 token 重试走幂等①）；支付在事务外编排
        store.delete(s.sid(), cmd.submitToken());
        return pay(placed, s.userId(), cmd, captchaVerified);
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
     * 本业务日（America/Los_Angeles）该账号已有的零元单（应付为 0 且未在待支付时关闭）是否已达上限。先数后落单不加锁：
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

    // ---------------------------------------------------------------- 支付编排

    private SubmitOrderView pay(
            OrderPlacementService.Placed placed, long userId, SubmitOrderCommand cmd, boolean captchaVerified) {
        return pay(new PayRequest(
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

    /** 支付编排的输入（下单即支付与重新支付共用）。 */
    public record PayRequest(
            String parentOrderNo,
            List<String> orderNos,
            Money amount,
            Instant payDeadline,
            long userId,
            CheckoutApi.PaymentMethodConfirmation paymentMethod,
            String captchaToken,
            String requestId,
            String clientIp,
            String sessionId,
            String deviceId,
            boolean captchaVerified) {

        public PayRequest(
                String parentOrderNo,
                List<String> orderNos,
                Money amount,
                Instant payDeadline,
                long userId,
                CheckoutApi.PaymentMethodConfirmation paymentMethod,
                String captchaToken,
                String requestId,
                String clientIp,
                String sessionId,
                String deviceId) {
            this(
                    parentOrderNo,
                    orderNos,
                    amount,
                    payDeadline,
                    userId,
                    paymentMethod,
                    captchaToken,
                    requestId,
                    clientIp,
                    sessionId,
                    deviceId,
                    false);
        }
    }

    /**
     * 转给支付的人机验证令牌（变更 iteration-4 #300、iteration-5 #848）：支付不能调用户模块校验令牌（#65），只检查“带了令牌”，
     * 所以只转交校验过的令牌：提交时已通过（captchaVerified），或人机验证启用且经 RiskApi.verifyChallenge 通过。
     * 人机验证未启用时任何令牌都不转交——否则随便一个字符串就能绕过支付的失败计数挑战；按 RiskApi 的口径，未启用时 CHALLENGE 即“稍后再试”。
     */
    String captchaForPayment(PayRequest req) {
        String token = req.captchaToken();
        if (token == null || token.isBlank()) {
            return null;
        }
        if (req.captchaVerified()) {
            return token;
        }
        if (risk.challengeConfig().provider() == null) {
            return null;
        }
        return risk.verifyChallenge("PAY:" + req.parentOrderNo(), token, req.clientIp()) ? token : null;
    }

    /**
     * startPayment → preparePaymentMethod → checkPaymentRisk → confirmPayment；支付失败返回 FAILED，不抛异常（订单已提交）。
     *
     * <p>PayableToken 由交易签名（父单号、应付金额、截止时间），支付模块只认签名金额，防止前端篡改；令牌只在服务端使用、不下发浏览器
     * （变更 iteration-2 #87）。requestId = 父单号:submitToken，作为支付侧幂等键。3DS 等需要买家操作时返回 REQUIRES_ACTION 与下一步。
     * 支付结果最终以支付成功事件为准，本方法返回的状态只用于页面跳转。
     */
    public SubmitOrderView pay(PayRequest req) {
        // 支付单按父单建，取父单业务身份（各子单身份的最近公共祖先，平台 SPI A4，platform-spi #16）；只在建支付单时写入。
        // 支付编排期间日志带业务身份（MDC biz_code，A7，platform-spi #62）
        String bizCode = bizCodes.parentBizCode(req.parentOrderNo());
        try (BizLogContext.Scope ignored = BizLogContext.open(bizCode)) {
            log.info(
                    "pay order: parent={}, orders={}, amount={}",
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount() == null ? null : req.amount().amount());
            return payWithBizCode(req, bizCode);
        }
    }

    private SubmitOrderView payWithBizCode(PayRequest req, String bizCode) {
        PayableToken token = issue(req.parentOrderNo(), req.userId(), req.amount(), req.payDeadline());
        // 零元单：应付以服务端金额为准，为 0 时不走支付渠道（忽略前端带来的支付方式），内部记“无需支付”后直接进入待发货（变更 iteration-5 #781）
        if (req.amount() != null && req.amount().isZero()) {
            return payZero(req, token, bizCode);
        }
        if (req.paymentMethod() == null || !req.paymentMethod().present()) {
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    null,
                    "FAILED",
                    null,
                    "PAYMENT_METHOD_REQUIRED");
        }
        if (req.paymentMethod().paidInChannel()) {
            return payInChannel(
                    req, token, bizCode, methodOf(req.paymentMethod().methodType()));
        }
        String payNo = null;
        try {
            PaymentMethodType method = methodOf(req.paymentMethod().methodType());
            PaymentApi.PaymentStartView start = payment.startPayment(new PaymentApi.StartPaymentCommand(
                    req.requestId(),
                    token,
                    method,
                    req.paymentMethod().savedMethodId(),
                    req.paymentMethod().savePaymentMethod(),
                    req.clientIp(),
                    req.sessionId(),
                    bizCode,
                    req.paymentMethod().payerOpenId(),
                    req.paymentMethod().clientType()));
            payNo = start.payNo();
            String no = payNo;
            // 先记支付单号（短事务），便于关单前 tryClose 与订单页查询；即使后续步骤失败也保留
            tx.executeWithoutResult(st ->
                    sql.setPayNo(req.parentOrderNo(), no, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
            PaymentApi.PaymentMethodPreviewView preview =
                    payment.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                            req.userId(),
                            start.payNo(),
                            start.txnNo(),
                            req.paymentMethod().confirmationRef(),
                            captchaForPayment(req),
                            req.clientIp(),
                            req.sessionId()));
            if (preview.captchaRequired()) {
                // 支付失败计数要求人机验证（#848）：不再做风控与确认，返回与渠道支付风控同一错误码，前端按人机验证配置挑战或提示稍后再试
                log.info("payment needs human verification: parent={}", req.parentOrderNo());
                return new SubmitOrderView(
                        req.parentOrderNo(),
                        req.orderNos(),
                        req.amount(),
                        req.payDeadline(),
                        token,
                        payNo,
                        "FAILED",
                        null,
                        UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            RiskTicketView ticket = checkPaymentRisk(new CheckPaymentRiskCommand(
                    req.userId(),
                    req.parentOrderNo(),
                    start.txnNo(),
                    preview.paymentIdentity(),
                    req.clientIp(),
                    req.sessionId(),
                    req.deviceId(),
                    identityType(method)));
            PaymentApi.PaymentConfirmView confirm = payment.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                    req.userId(),
                    start.payNo(),
                    start.txnNo(),
                    req.paymentMethod().confirmationRef(),
                    ticket.riskTicket(),
                    req.clientIp(),
                    req.sessionId()));
            String status = status(confirm.status(), confirm.nextAction());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    start.payNo(),
                    status,
                    "REQUIRES_ACTION".equals(status) && confirm.nextAction() != null
                            ? confirm.nextAction().value()
                            : null,
                    confirm.failReason() == null ? null : confirm.failReason().name());
        } catch (BizException e) {
            // 订单已提交：支付失败不影响订单，买家可在 pay_deadline 前重新支付
            log.info("payment failed: parent={}, code={}", req.parentOrderNo(), e.code());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "FAILED",
                    null,
                    e.code());
        }
    }

    /**
     * 微信支付（中国站 C3-1c，cn-#31）、支付宝（C3-2，cn-#32）：没有服务端确认，start 即在微信建单并下发调起参数（JSAPI）或二维码（Native），
     * 或签好支付宝收银台的跳转地址，买家此后随时可付；
     * 所以风控在 start 之前按账号评估（与零元单同口径：账号、IP、设备，没有支付方式身份），BLOCK / 未过的 CHALLENGE 不下发。
     * 按卡限购与营销按支付方式身份复核没有口径，不调用。返回 REQUIRES_ACTION 与下一步动作；结果以回调与查单为准，前端轮询支付结果。
     */
    private SubmitOrderView payInChannel(PayRequest req, PayableToken token, String bizCode, PaymentMethodType method) {
        String payNo = null;
        try {
            String verdict = zeroPayRisk(req);
            if (!"ALLOW".equals(verdict)) {
                log.info("{} held by risk: parent={}, verdict={}", method, req.parentOrderNo(), verdict);
                return new SubmitOrderView(
                        req.parentOrderNo(),
                        req.orderNos(),
                        req.amount(),
                        req.payDeadline(),
                        token,
                        null,
                        "FAILED",
                        null,
                        "BLOCK".equals(verdict)
                                ? UserError.RISK_BLOCKED.name()
                                : UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            PaymentApi.PaymentStartView start = payment.startPayment(new PaymentApi.StartPaymentCommand(
                    req.requestId(),
                    token,
                    method,
                    null,
                    false,
                    req.clientIp(),
                    req.sessionId(),
                    bizCode,
                    req.paymentMethod().payerOpenId(),
                    req.paymentMethod().clientType()));
            payNo = start.payNo();
            String no = payNo;
            tx.executeWithoutResult(st ->
                    sql.setPayNo(req.parentOrderNo(), no, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
            PaymentApi.FrontAction fa = start.frontAction();
            boolean action = fa != null && fa.value() != null && !"NONE".equals(fa.type());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    action ? "REQUIRES_ACTION" : "PROCESSING",
                    action ? fa.value() : null,
                    null,
                    action ? fa.type() : null);
        } catch (BizException e) {
            log.info("{} start failed: parent={}, code={}", method, req.parentOrderNo(), e.code());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "FAILED",
                    null,
                    e.code());
        }
    }

    /**
     * 零元单的“付款”（变更 iteration-5 #781）：没有支付方式身份，按账号做付款风控 assess(CONFIRM_PAYMENT)（账号、IP、设备；不带支付方式属性），
     * BLOCK 不结算（订单停在待支付，到期关单释放券与库存）；CHALLENGE 须本次带的人机验证令牌校验通过。按卡限购与营销 checkIdentityOnPay
     * 都以支付方式身份为口径，零元单没有，不调用（券的每人限领在领券时已按账号校验，补偿券本就不按支付方式复核）。
     * 通过后 PaymentApi.settleWithoutCharge：支付单 PAID 并发 PaySucceeded，订单推进与卡支付同一监听器（OrderPaymentListener）。
     */
    private SubmitOrderView payZero(PayRequest req, PayableToken token, String bizCode) {
        String payNo = null;
        try {
            String verdict = zeroPayRisk(req);
            if (!"ALLOW".equals(verdict)) {
                log.info("zero-pay order held by risk: parent={}, verdict={}", req.parentOrderNo(), verdict);
                return new SubmitOrderView(
                        req.parentOrderNo(),
                        req.orderNos(),
                        req.amount(),
                        req.payDeadline(),
                        token,
                        null,
                        "FAILED",
                        null,
                        "BLOCK".equals(verdict)
                                ? UserError.RISK_BLOCKED.name()
                                : UserError.RISK_CHALLENGE_REQUIRED.name());
            }
            PaymentApi.PaymentStartView v = payment.settleWithoutCharge(
                    new PaymentApi.SettleZeroCommand(req.requestId(), token, req.clientIp(), req.sessionId(), bizCode));
            payNo = v.payNo();
            String no = payNo;
            tx.executeWithoutResult(st ->
                    sql.setPayNo(req.parentOrderNo(), no, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "SUCCEEDED",
                    null,
                    null);
        } catch (BizException e) {
            log.info("zero-pay settle failed: parent={}, code={}", req.parentOrderNo(), e.code());
            return new SubmitOrderView(
                    req.parentOrderNo(),
                    req.orderNos(),
                    req.amount(),
                    req.payDeadline(),
                    token,
                    payNo,
                    "FAILED",
                    null,
                    e.code());
        }
    }

    /** 零元单付款风控：ALLOW / CHALLENGE / BLOCK；CHALLENGE 带了经校验的人机验证令牌按 ALLOW。风控不可用放行（与卡支付一致）。 */
    private String zeroPayRisk(PayRequest req) {
        try {
            RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                    UUID.randomUUID().toString(),
                    RiskApi.RiskScene.CONFIRM_PAYMENT,
                    "BUYER",
                    String.valueOf(req.userId()),
                    null,
                    null,
                    req.clientIp(),
                    req.deviceId(),
                    req.parentOrderNo(),
                    Map.of()));
            if (a == null || a.verdict() == RiskApi.RiskVerdict.ALLOW) {
                return "ALLOW";
            }
            if (a.verdict() == RiskApi.RiskVerdict.CHALLENGE && challengeVerified(req)) {
                return "ALLOW";
            }
            return a.verdict().name();
        } catch (RuntimeException e) {
            log.warn("zero-pay risk assess degraded to ALLOW: parent={}", req.parentOrderNo(), e);
            return "ALLOW";
        }
    }

    /** 本次提交已通过人机验证（提交时校验过），或启用人机验证且带来的令牌经 RiskApi.verifyChallenge 通过。 */
    private boolean challengeVerified(PayRequest req) {
        if (req.captchaVerified()) {
            return true;
        }
        String token = req.captchaToken();
        return token != null
                && !token.isBlank()
                && risk.challengeConfig().provider() != null
                && risk.verifyChallenge("PAY:" + req.parentOrderNo(), token, req.clientIp());
    }

    /**
     * 迭代 2 只有卡：Apple Pay / Google Pay 是卡的钱包形态，一律按 CARD 发起（变更 iteration-2 #61）；迭代 5 切片 5E 追加 PAYPAL
     * （confirmationRef 为已批准的 PayPal 订单号）；中国站 C3-1c 追加 WECHAT_PAY、ALIPAY（Apple Pay / Google Pay 仍按 CARD）。
     */
    static PaymentMethodType methodOf(String type) {
        if ("PAYPAL".equalsIgnoreCase(type)) {
            return PaymentMethodType.PAYPAL;
        }
        if ("WECHAT_PAY".equalsIgnoreCase(type)) {
            return PaymentMethodType.WECHAT_PAY;
        }
        if ("ALIPAY".equalsIgnoreCase(type)) {
            return PaymentMethodType.ALIPAY;
        }
        return PaymentMethodType.CARD;
    }

    /** 风控的支付方式身份类型（RiskApi.ATTR_PAYMENT_TYPE）：PayPal 为 PAYPAL（payer id），其余为 CARD（卡指纹，含钱包）。 */
    static String identityType(PaymentMethodType method) {
        return method == PaymentMethodType.PAYPAL ? "PAYPAL" : "CARD";
    }

    // ---------------------------------------------------------------- PayPal 落单前建单（迭代 5 切片 5E）

    /** 结算页 PayPal 按钮：按本 token 的 CONFIRM 快照应付金额建 PayPal 订单（幂等：会话 + token）。 */
    public CheckoutApi.WalletOrderView createPayPalOrder(CheckoutSession s, String submitToken) {
        if (submitToken == null || !submitToken.equals(s.currentToken())) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        CheckoutSnapshot snapshot = store.snapshot(submitToken);
        if (snapshot == null
                || snapshot.payAmount() == null
                || !snapshot.payAmount().isPositive()) {
            throw new BizException(TradeError.CHECKOUT_SUBMIT_TOKEN_INVALID);
        }
        return walletOrder("chk:" + s.sid() + ":" + submitToken, s.userId(), snapshot.payAmount());
    }

    /** 经支付建 PayPal 订单（结算页与重新支付共用）。 */
    public CheckoutApi.WalletOrderView walletOrder(String requestId, long userId, Money amount) {
        PaymentApi.WalletOrderStartView w = payment.createWalletOrder(new PaymentApi.CreateWalletOrderCommand(
                requestId, PaymentMethodType.PAYPAL, userId, amount, null, null));
        return new CheckoutApi.WalletOrderView(w.provider(), w.channelOrderId(), w.approveUrl(), w.amount());
    }

    static String status(TxnStatus s, PaymentApi.FrontAction next) {
        if (s == null) {
            return "PROCESSING";
        }
        return switch (s) {
            case SUCCEEDED -> "SUCCEEDED";
            case FAILED, CANCELED -> "FAILED";
            default -> next != null && next.value() != null ? "REQUIRES_ACTION" : "PROCESSING";
        };
    }

    public PayableToken issue(String parentOrderNo, long userId, Money amount, Instant payDeadline) {
        return signer.signed(new PayableToken(
                parentOrderNo, PayerType.BUYER, userId, amount, "NORMAL", payDeadline, clock.instant(), null));
    }

    /**
     * 同一 submitToken 的重复提交：返回首次结果，支付状态取支付模块当前状态。
     * 仍待支付且未过期时重新签发 PayableToken，前端可直接继续支付；已关闭返回 FAILED（ORDER_CLOSED）。
     */
    SubmitOrderView replay(ParentOrderRow p) {
        List<String> orderNos =
                orders.ordersOf(p.parentOrderNo).stream().map(o -> o.orderNo).toList();
        Money amount = Money.of(p.totalPayAmount, SiteContext.currency());
        Instant deadline = p.payDeadline.toInstant(ZoneOffset.UTC);
        String status;
        String failReason = null;
        String payNo = p.payNo;
        if (PayStatus.PAID.is(p.payStatus)) {
            status = "SUCCEEDED";
        } else if (PayStatus.CLOSED.is(p.payStatus)) {
            status = "FAILED";
            failReason = "ORDER_CLOSED";
        } else {
            status = "FAILED";
            try {
                PaymentApi.PayOrderView v = payment.queryByParentOrder(p.parentOrderNo);
                payNo = v.payNo();
                if (v.status() == com.yuanyuan.payment.api.PayOrderStatus.PAID) {
                    status = "SUCCEEDED";
                } else if (v.transactions() != null && !v.transactions().isEmpty()) {
                    PaymentApi.TxnView last = v.transactions().getLast();
                    status = last.status() == TxnStatus.SUCCEEDED
                            ? "SUCCEEDED"
                            : last.status().isFinal() ? "FAILED" : "PROCESSING";
                    failReason =
                            last.failReason() == null ? null : last.failReason().name();
                }
            } catch (BizException e) {
                failReason = e.code();
            }
        }
        PayableToken token = PayStatus.UNPAID.is(p.payStatus) && clock.instant().isBefore(deadline)
                ? issue(p.parentOrderNo, p.userId, amount, deadline)
                : null;
        return new SubmitOrderView(p.parentOrderNo, orderNos, amount, deadline, token, payNo, status, null, failReason);
    }

    // ---------------------------------------------------------------- 付款风控

    /**
     * 付款确认前：按支付方式身份限购（CARD）、用户风控 assess(CONFIRM_PAYMENT)、营销 checkIdentityOnPay；回填 purchase_record.card_fingerprint 与
     * parent_order.risk_identity.paymentIdentityHash；ALLOW / CHALLENGE / BLOCK 都签发 RiskTicket（5 分钟，绑定父单号、txnNo 与支付方式身份）。
     */
    public RiskTicketView checkPaymentRisk(CheckPaymentRiskCommand cmd) {
        ParentOrderRow p = orders.parent(cmd.parentOrderNo());
        if (p == null || p.userId != cmd.userId()) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        String decision = "ALLOW";
        String reason = null;
        String message = null;
        Boolean cardOk = tx.execute(st -> limits.checkCard(p.parentOrderNo, cmd.paymentIdentity()));
        if (!Boolean.TRUE.equals(cardOk)) {
            decision = "BLOCK";
            reason = "LIMIT_EXCEEDED_BY_PAYMENT";
            message = "You've reached the purchase limit for an item in this order.";
        }
        if ("ALLOW".equals(decision)) {
            PromotionCalcApi.IdentityCheckResult promo =
                    promotion.checkIdentityOnPay(p.parentOrderNo, cmd.paymentIdentity());
            if (promo != null && !promo.allowed()) {
                decision = "BLOCK";
                reason = promo.reasonCode();
                message = "A promotion in this order can't be used with this payment method.";
            }
        }
        if ("ALLOW".equals(decision)) {
            try {
                RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                        UUID.randomUUID().toString(),
                        RiskApi.RiskScene.CONFIRM_PAYMENT,
                        "BUYER",
                        String.valueOf(cmd.userId()),
                        null,
                        null,
                        cmd.clientIp(),
                        cmd.deviceId(),
                        cmd.parentOrderNo(),
                        cmd.paymentIdentity() == null
                                ? Map.of()
                                : Map.of(
                                        RiskApi.ATTR_PAYMENT_TYPE,
                                        cmd.paymentIdentityType() == null ? "CARD" : cmd.paymentIdentityType(),
                                        RiskApi.ATTR_PAYMENT_HASH,
                                        cmd.paymentIdentity())));
                if (a != null && a.verdict() != RiskApi.RiskVerdict.ALLOW) {
                    decision = a.verdict().name();
                    reason = a.reasonCodes() == null || a.reasonCodes().isEmpty()
                            ? null
                            : a.reasonCodes().getFirst();
                    message = a.verdict() == RiskApi.RiskVerdict.BLOCK
                            ? UserError.RISK_BLOCKED.defaultMessage()
                            : UserError.RISK_CHALLENGE_REQUIRED.defaultMessage();
                }
            } catch (RuntimeException e) {
                // 风控不可用时放行（fail-open）：不因风控故障阻断已落单订单的支付；支付渠道侧仍有 3DS 等校验
                log.warn("payment risk assess degraded to ALLOW: parent={}", cmd.parentOrderNo(), e);
            }
        }
        if (cmd.paymentIdentity() != null) {
            Map<String, String> identity = new LinkedHashMap<>(
                    TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {}) == null
                            ? Map.of()
                            : TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {}));
            identity.put("paymentIdentityHash", cmd.paymentIdentity());
            tx.executeWithoutResult(st -> sql.setRiskIdentity(
                    p.parentOrderNo,
                    TradeJson.write(identity),
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
        }
        RiskTicket ticket = signer.signed(new RiskTicket(
                p.parentOrderNo,
                cmd.txnNo(),
                cmd.paymentIdentity(),
                decision,
                reason,
                clock.instant().plus(RISK_TICKET_TTL),
                null));
        return new RiskTicketView(decision, reason, ticket, message);
    }

    // ---------------------------------------------------------------- 提交结果

    /** 提交结果查询（前端提交超时后轮询）：已落单 CREATED、处理中 PROCESSING、否则按废单记录返回 ABORTED 与原因。 */
    public SubmitResultView getSubmitResult(long userId, String submitToken) {
        ParentOrderRow p = orders.parentByToken(submitToken);
        if (p != null) {
            if (p.userId != userId) {
                throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
            }
            return new SubmitResultView("CREATED", p.parentOrderNo, replay(p), null);
        }
        if (store.processing(submitToken)) {
            return new SubmitResultView("PROCESSING", null, null, null);
        }
        String reason = sql.abortReason(submitToken, userId);
        return new SubmitResultView("ABORTED", null, null, reason == null ? "NOT_SUBMITTED" : reason);
    }
}
