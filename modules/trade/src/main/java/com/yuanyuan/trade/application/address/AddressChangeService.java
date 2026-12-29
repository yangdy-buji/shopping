package com.yuanyuan.trade.application.address;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.OrderAddressChanged;
import com.yuanyuan.events.trade.OrderFeeDiffBrief;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.application.checkout.CheckoutCalculator;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.application.order.OrderViews;
import com.yuanyuan.trade.domain.BizCodes;
import com.yuanyuan.trade.infrastructure.AddressChangeMapper;
import com.yuanyuan.trade.infrastructure.AddressChangeRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * 付款后改收货地址（交易“付款后改收货地址”；专题“交易状态机与钱货一致性”§8；“价格与金额一致性”§5.1；变更 iteration-3 #23、#104）。
 *
 * <ol>
 *   <li>试算（previewAddressChange 与 changeAddress 共用）：{@link AddressChangePlanner}（可改判定、运费按重量分摊、按父单重算税、只退不补、预计送达）
 *   <li>改：OrderActionPolicy（MODIFY_ADDRESS）→ RiskApi.assess（ORDER_ADDRESS_CHANGE；CHALLENGE 须带通过验证的 challengeToken，BLOCK 拒绝，
 *       原因码 MANUAL_REVIEW 时履约加风控暂停）→ 履约 updateReceiver 逐个更新发货单（失败则把已更新的按旧地址回滚，整单拒绝）→
 *       本地事务：order_address_change（新旧地址 AES-GCM 密文）、各子单收货快照与 address_version + 1、父单次数 + 1、订单日志、OrderAddressChanged
 *       （运营另记审计）→ 事务外以变更单号发起差额退款（PaymentApi.refund，ADDRESS_CHANGE；监听 OrderAddressChanged 兜底重试）
 *   <li>RefundSucceeded(ADDRESS_CHANGE) 后写退款账本并逐子单发 OrderAdjustmentRefunded（{@link AddressRefundListener}）；税务交易按新地址调整由
 *       {@link AddressRefundListener} 监听 OrderAddressChanged 调 TaxProvider.adjust
 * </ol>
 * 外部调用（风控、履约、支付、税务）都不在本地事务内。
 */
@Service
public class AddressChangeService {

    private static final Logger log = LoggerFactory.getLogger(AddressChangeService.class);

    /** fee_diffs 每个子单一条（after* 为本次改后的有效金额，下一次改地址以它为旧值）。 */
    public record FeeEntry(
            String orderNo,
            BigDecimal freightDiff,
            BigDecimal taxDiff,
            BigDecimal refund,
            BigDecimal freightRefund,
            BigDecimal promoRefund,
            BigDecimal taxRefund,
            BigDecimal feeRefund,
            BigDecimal afterFreight,
            BigDecimal afterShippingPromo,
            BigDecimal afterTax,
            BigDecimal afterFee) {}

    private final OrderLines orders;
    private final OrderViews views;
    private final OrderActionPolicy policy;
    private final OrderProgressMapper progress;
    private final AddressChangeMapper changes;
    private final AddressChangePlanner planner;
    private final CheckoutCalculator calculator;
    private final FulfillmentApi fulfillment;
    private final RiskApi risk;
    private final PaymentApi payment;
    private final AuditApi audit;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;

    AddressChangeService(
            OrderLines orders,
            OrderViews views,
            OrderActionPolicy policy,
            OrderProgressMapper progress,
            AddressChangeMapper changes,
            AddressChangePlanner planner,
            CheckoutCalculator calculator,
            FulfillmentApi fulfillment,
            RiskApi risk,
            PaymentApi payment,
            AuditApi audit,
            SecretCipher cipher,
            IdGenerator ids,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock) {
        this.orders = orders;
        this.views = views;
        this.policy = policy;
        this.progress = progress;
        this.changes = changes;
        this.planner = planner;
        this.calculator = calculator;
        this.fulfillment = fulfillment;
        this.risk = risk;
        this.payment = payment;
        this.audit = audit;
        this.cipher = cipher;
        this.ids = ids;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 买家

    public BuyerOrderApi.AddressChangePreview previewForBuyer(long userId, String parentOrderNo, long addressId) {
        ParentOrderRow p = ownedParent(userId, parentOrderNo);
        ReceiverSnapshot neu = calculator.receiver(userId, addressId);
        return preview(planner.plan(p, neu));
    }

    public BuyerOrderApi.AddressChangeResult changeByBuyer(BuyerOrderApi.ChangeAddressCommand cmd) {
        ParentOrderRow p = ownedParent(cmd.userId(), cmd.parentOrderNo());
        String requestId = AddressChangeRules.requestKey("B:" + cmd.requestId());
        BuyerOrderApi.AddressChangeResult done = replay(requestId, p.parentOrderNo);
        if (done != null) {
            return done;
        }
        ReceiverSnapshot neu = calculator.receiver(cmd.userId(), cmd.addressId());
        return change(new ChangeRequest(
                p,
                neu,
                requestId,
                cmd.expectedVersion(),
                Viewer.BUYER,
                cmd.userId(),
                null,
                cmd.challengeToken(),
                cmd.clientIp(),
                cmd.deviceId(),
                "WEB"));
    }

    public BuyerOrderApi.AddressChangePreview previewForOps(String parentOrderNo, ReceiverSnapshot receiver) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return preview(planner.plan(p, verified(withCurrentContact(p, receiver))));
    }

    /** 运营代改：规则同买家，原因必填，记审计（与本地变更同一事务；差额退款在事务外）。 */
    public BuyerOrderApi.AddressChangeResult changeByOps(OpsOrderApi.ChangeAddressByOpsCommand cmd) {
        if (cmd.reason() == null || cmd.reason().isBlank()) {
            throw new BizException(
                    TradeError.TRADE_ACTION_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "reasonRequired"));
        }
        ParentOrderRow p = orders.parent(cmd.parentOrderNo());
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        String requestId = AddressChangeRules.requestKey("O:" + cmd.requestId());
        BuyerOrderApi.AddressChangeResult done = replay(requestId, p.parentOrderNo);
        if (done != null) {
            return done;
        }
        return change(new ChangeRequest(
                p,
                verified(withCurrentContact(p, cmd.receiver())),
                requestId,
                cmd.expectedVersion(),
                Viewer.OPS,
                cmd.opsId(),
                cmd.reason(),
                null,
                null,
                null,
                "ADMIN"));
    }

    private static BuyerOrderApi.AddressChangePreview preview(AddressChangePlanner.Plan plan) {
        return new BuyerOrderApi.AddressChangePreview(
                plan.modifiable(),
                plan.reasonCode(),
                plan.entries().stream()
                        .map(e -> new BuyerOrderApi.OrderFeeDiff(
                                e.orderNo(),
                                Money.of(e.freightDiff(), SiteContext.currency()),
                                Money.of(e.taxDiff(), SiteContext.currency())))
                        .toList(),
                Money.of(plan.refund(), SiteContext.currency()),
                plan.newLatest(),
                plan.addressVersion(),
                plan.remaining());
    }

    // ---------------------------------------------------------------- 改

    /** 一次改地址请求（买家与运营共用）；fromVersion = expectedVersion。 */
    private record ChangeRequest(
            ParentOrderRow parent,
            ReceiverSnapshot receiver,
            String requestId,
            int expectedVersion,
            Viewer viewer,
            long operatorId,
            String reason,
            String challengeToken,
            String ip,
            String deviceId,
            String channel) {

        int toVersion() {
            return expectedVersion + 1;
        }

        /** order_log / order_address_change / 风控的操作人类型。 */
        String operatorType() {
            return viewer == Viewer.OPS ? OperatorType.OPS.name() : OperatorType.BUYER.name();
        }
    }

    /** 外部校验通过后确定的变更：变更单号、旧地址、是否跨州、风控结论。 */
    private record Change(
            String changeNo, ReceiverSnapshot old, boolean crossState, RiskApi.RiskAssessment assessment) {}

    /**
     * 改地址编排（外部调用都不在本地事务内）：先比地址版本 → 试算 → 可执行操作判定 → 风控 → 履约逐单 updateReceiver（失败按旧地址回滚已更新的）→
     * 本地事务落库（失败同样回滚履约）→ 事务外差额退款（失败由 OrderAddressChanged 监听兜底）。
     */
    private BuyerOrderApi.AddressChangeResult change(ChangeRequest req) {
        ParentOrderRow p = req.parent();
        ReceiverSnapshot neu = req.receiver();
        int expectedVersion = req.expectedVersion();
        List<TradeOrderRow> subs = planner.physical(p.parentOrderNo);
        // 先比版本：客户端看到的是旧地址时直接要求刷新
        if (!subs.isEmpty()
                && subs.getFirst().addressVersion != null
                && subs.getFirst().addressVersion != expectedVersion) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        AddressChangePlanner.Plan plan = planner.plan(p, neu);
        if (!plan.modifiable()) {
            throw AddressChangeRules.rejection(plan);
        }
        if (plan.addressVersion() != expectedVersion) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        TradeOrderRow first = subs.getFirst();
        policy.check(OrderActionCodes.MODIFY_ADDRESS, views.context(first, p, true), req.viewer(), clock.instant());
        ReceiverSnapshot old = TradeJson.read(first.receiverSnapshot, ReceiverSnapshot.class);
        boolean crossState = old == null || !Objects.equals(old.state(), neu.state());
        Change change = new Change("AC" + ids.nextId(), old, crossState, assess(req, crossState));
        boolean riskHold = change.assessment().reasonCodes() != null
                && change.assessment().reasonCodes().contains("MANUAL_REVIEW");
        int toVersion = req.toVersion();
        List<TradeOrderRow> updated = new ArrayList<>();
        for (TradeOrderRow o : subs) {
            FulfillmentApi.UpdateReceiverResult r = fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                    change.changeNo(),
                    o.orderNo,
                    AddressChangeRules.address(neu),
                    expectedVersion,
                    toVersion,
                    riskHold));
            if (r == null || !r.success()) {
                rollback(change.changeNo(), updated, old, toVersion, expectedVersion);
                throw AddressChangeRules.failure(r == null ? null : r.failReason());
            }
            updated.add(o);
        }
        AddressChangeRow row;
        try {
            row = tx.execute(s -> persist(req, subs, plan, change));
        } catch (RuntimeException e) {
            rollback(change.changeNo(), updated, old, toVersion, expectedVersion);
            throw e;
        }
        String refundNo = null;
        if (row.refundAmount.signum() > 0) {
            refundNo = requestRefund(row, first.payNo == null ? p.payNo : first.payNo);
        }
        return new BuyerOrderApi.AddressChangeResult(
                change.changeNo(), toVersion, Money.of(row.refundAmount, SiteContext.currency()), refundNo);
    }

    /** 本地事务：父单次数 + 1（条件更新）、各子单收货快照与 address_version（条件：版本未变、未出库）、订单日志、变更单、事件与审计。 */
    private AddressChangeRow persist(
            ChangeRequest req, List<TradeOrderRow> subs, AddressChangePlanner.Plan plan, Change change) {
        ParentOrderRow p = req.parent();
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int count = p.addressChangeCount == null ? 0 : p.addressChangeCount;
        if (progress.bumpAddressChangeCount(p.parentOrderNo, count, now) == 0) {
            throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
        }
        String json = TradeJson.write(req.receiver());
        for (TradeOrderRow o : subs) {
            LocalDate[] promise = plan.newPromises().getOrDefault(o.orderNo, new LocalDate[] {null, null});
            if (progress.changeReceiver(
                            o.orderNo, json, req.expectedVersion(), req.toVersion(), promise[0], promise[1], now)
                    == 0) {
                throw new BizException(TradeError.TRADE_ADDRESS_VERSION_CONFLICT);
            }
            orders.log(
                    o.orderNo,
                    o.status,
                    o.status,
                    OrderTrigger.MODIFY_ADDRESS.name(),
                    req.operatorType(),
                    req.operatorId(),
                    change.changeNo(),
                    now);
        }
        AddressChangeRow row = changeRow(req, plan, change, json, now);
        changes.insert(row);
        publishChanged(req, subs, plan, change);
        if (req.viewer() == Viewer.OPS) {
            auditOps(req, subs, plan, change);
        }
        return row;
    }

    /** 变更单：新旧收货地址只存 AES-GCM 密文（PII 不落明文），州单独存明文供报表与风控。 */
    private AddressChangeRow changeRow(
            ChangeRequest req, AddressChangePlanner.Plan plan, Change change, String json, LocalDateTime now) {
        ReceiverSnapshot old = change.old();
        RiskApi.RiskAssessment assessment = change.assessment();
        AddressChangeRow row = new AddressChangeRow();
        row.id = ids.nextId();
        row.changeNo = change.changeNo();
        row.parentOrderNo = req.parent().parentOrderNo;
        row.requestId = req.requestId();
        row.fromVersion = req.expectedVersion();
        row.toVersion = req.toVersion();
        row.oldReceiverEnc = cipher.encrypt(TradeJson.write(old).getBytes(StandardCharsets.UTF_8));
        row.newReceiverEnc = cipher.encrypt(json.getBytes(StandardCharsets.UTF_8));
        row.oldState = old == null || old.state() == null ? "" : old.state();
        row.newState = req.receiver().state();
        row.feeDiffs = TradeJson.write(plan.entries());
        row.refundAmount = plan.refund();
        row.refundStatus = plan.refund().signum() > 0 ? "PROCESSING" : "NONE";
        row.riskVerdict = assessment.verdict().name();
        row.riskReasons = TradeJson.write(assessment.reasonCodes() == null ? List.of() : assessment.reasonCodes());
        row.operatorType = req.operatorType();
        row.operatorId = req.operatorId();
        row.channel = req.channel();
        row.reason = req.reason();
        row.currency = SiteContext.currencyCode();
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    /** OrderAddressChanged 不带地址明文，只带州与 zip3（事件不得出现个人信息）。 */
    private void publishChanged(
            ChangeRequest req, List<TradeOrderRow> subs, AddressChangePlanner.Plan plan, Change change) {
        ReceiverSnapshot neu = req.receiver();
        events.publishEvent(new OrderAddressChanged(
                UUID.randomUUID().toString(),
                req.parent().parentOrderNo,
                clock.instant(),
                change.changeNo(),
                req.parent().userId,
                subs.stream().map(o -> o.orderNo).toList(),
                req.toVersion(),
                neu.state(),
                neu.zip().length() < 3 ? neu.zip() : neu.zip().substring(0, 3),
                change.crossState(),
                plan.entries().stream()
                        .map(e -> new OrderFeeDiffBrief(
                                e.orderNo(),
                                Money.of(e.freightDiff(), SiteContext.currency()),
                                Money.of(e.taxDiff(), SiteContext.currency())))
                        .toList(),
                Money.of(plan.refund(), SiteContext.currency()),
                req.operatorType(),
                BizCodes.commonAncestor(subs.stream().map(o -> o.bizCode).toList())));
    }

    /** 运营代改的审计，与本地变更同一事务。 */
    private void auditOps(ChangeRequest req, List<TradeOrderRow> subs, AddressChangePlanner.Plan plan, Change change) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("changeNo", change.changeNo());
        detail.put("fromVersion", req.expectedVersion());
        detail.put("toVersion", req.toVersion());
        detail.put("newState", req.receiver().state());
        detail.put("refund", plan.refund().toPlainString());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                req.operatorId(),
                subs.getFirst().sellerId,
                "trade.order.change_address",
                "PARENT_ORDER",
                req.parent().parentOrderNo,
                detail,
                req.reason(),
                null));
    }

    /** 差额退款（幂等键 ADDRESS_CHANGE + 变更单号）；失败不影响改地址结果，由 OrderAddressChanged 监听兜底重试。 */
    public String requestRefund(AddressChangeRow row, String payNo) {
        try {
            PaymentApi.RefundView v = payment.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.ADDRESS_CHANGE,
                    row.changeNo,
                    payNo,
                    null,
                    Money.of(row.refundAmount, SiteContext.currency()),
                    "ADDRESS_CHANGE",
                    refundedOrder(row)));
            changes.markRefund(
                    row.changeNo, v.refundNo(), "PROCESSING", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            return v.refundNo();
        } catch (RuntimeException e) {
            log.warn("address change refund request failed, will retry: change={}", row.changeNo, e);
            return null;
        }
    }

    /** 只有一张子单有差额时指明它：平台入驻商家的货款在商家账户里，退款要知道从哪家出。 */
    private static String refundedOrder(AddressChangeRow row) {
        List<FeeEntry> entries = TradeJson.read(row.feeDiffs, new TypeReference<List<FeeEntry>>() {});
        List<String> refunded = entries == null
                ? List.of()
                : entries.stream()
                        .filter(e -> e.refund().signum() > 0)
                        .map(FeeEntry::orderNo)
                        .toList();
        return refunded.size() == 1 ? refunded.getFirst() : null;
    }

    /** 改地址风控（ORDER_ADDRESS_CHANGE）：BLOCK 拒绝；CHALLENGE 须带通过验证的 challengeToken。requestId 由幂等键确定性生成，重试不重复计频。 */
    private RiskApi.RiskAssessment assess(ChangeRequest req, boolean crossState) {
        ParentOrderRow p = req.parent();
        String riskRequestId = AddressChangeRules.riskRequestId(req.requestId());
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("crossState", String.valueOf(crossState));
        attrs.put("changeCount", String.valueOf(p.addressChangeCount == null ? 0 : p.addressChangeCount));
        attrs.put("newState", req.receiver().state());
        RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                riskRequestId,
                RiskApi.RiskScene.ORDER_ADDRESS_CHANGE,
                req.operatorType(),
                String.valueOf(req.viewer() == Viewer.OPS ? req.operatorId() : p.userId),
                null,
                null,
                req.ip(),
                req.deviceId(),
                p.parentOrderNo,
                attrs));
        if (a.verdict() == RiskApi.RiskVerdict.BLOCK) {
            throw new BizException(UserError.RISK_BLOCKED);
        }
        if (a.verdict() == RiskApi.RiskVerdict.CHALLENGE
                && (req.challengeToken() == null
                        || !risk.verifyChallenge(riskRequestId, req.challengeToken(), req.ip()))) {
            throw new BizException(UserError.RISK_CHALLENGE_REQUIRED);
        }
        return a;
    }

    private void rollback(
            String changeNo, List<TradeOrderRow> updated, ReceiverSnapshot old, int currentVersion, int oldVersion) {
        for (TradeOrderRow o : updated) {
            try {
                fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                        changeNo + "-RB",
                        o.orderNo,
                        AddressChangeRules.address(old),
                        currentVersion,
                        oldVersion,
                        false));
            } catch (RuntimeException e) {
                log.error(
                        "address change rollback on delivery failed, manual handling required: change={}, order={}",
                        changeNo,
                        o.orderNo,
                        e);
            }
        }
    }

    private BuyerOrderApi.AddressChangeResult replay(String requestId, String parentOrderNo) {
        AddressChangeRow r = changes.selectOne(new QueryWrapper<AddressChangeRow>().eq("request_id", requestId));
        if (r == null) {
            return null;
        }
        if (!parentOrderNo.equals(r.parentOrderNo)) {
            throw new BizException(
                    TradeError.TRADE_ACTION_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "requestIdUsed"));
        }
        return new BuyerOrderApi.AddressChangeResult(
                r.changeNo, r.toVersion, Money.of(r.refundAmount, SiteContext.currency()), r.refundNo);
    }

    private ParentOrderRow ownedParent(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return p;
    }

    /** 运营只录入地址：邮箱（账号邮箱）与未填写的电话、收件人沿用当前收货快照，不能因代改丢失。 */
    private ReceiverSnapshot withCurrentContact(ParentOrderRow p, ReceiverSnapshot r) {
        if (r == null) {
            return null;
        }
        List<TradeOrderRow> subs = planner.physical(p.parentOrderNo);
        ReceiverSnapshot cur =
                subs.isEmpty() ? null : TradeJson.read(subs.getFirst().receiverSnapshot, ReceiverSnapshot.class);
        if (cur == null) {
            return r;
        }
        return new ReceiverSnapshot(
                blank(r.name()) ? cur.name() : r.name(),
                blank(r.phone()) ? cur.phone() : r.phone(),
                blank(r.email()) ? cur.email() : r.email(),
                r.line1(),
                r.line2(),
                r.city(),
                r.state(),
                r.zip(),
                r.country(),
                r.verified(),
                r.poBox(),
                r.military(),
                r.residential(),
                r.normalizedHash(),
                r.district(),
                r.regionCode());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 运营录入的地址：经履约地址校验补全分类（PO Box / APO / FPO / 住宅）。 */
    private ReceiverSnapshot verified(ReceiverSnapshot r) {
        if (r == null) {
            throw new BizException(TradeError.TRADE_ADDRESS_UNDELIVERABLE);
        }
        FulfillmentApi.AddressCheckView check = fulfillment.verifyAddress(AddressChangeRules.address(r));
        boolean poBox = r.poBox() || check != null && check.poBox();
        boolean military = r.military() || check != null && check.military();
        return new ReceiverSnapshot(
                r.name(),
                r.phone(),
                r.email(),
                r.line1(),
                r.line2(),
                r.city(),
                r.state(),
                r.zip(),
                r.country() == null ? SiteContext.country() : r.country(),
                check != null && check.deliverable(),
                poBox,
                military,
                check == null ? r.residential() : check.residential(),
                r.normalizedHash(),
                r.district(),
                r.regionCode());
    }

    public static List<FeeEntry> feeEntries(String json) {
        List<FeeEntry> v = TradeJson.read(json, new TypeReference<List<FeeEntry>>() {});
        return v == null ? List.of() : v;
    }

    public AddressChangeRow find(String changeNo) {
        return changes.selectOne(new QueryWrapper<AddressChangeRow>().eq("change_no", changeNo));
    }
}
