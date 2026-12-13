package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.blankToEmpty;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.OpsCaseApi.ApprovalRuleDto;
import com.yuanyuan.cs.api.OpsCaseApi.CompensationQuery;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.ApprovalPolicy;
import com.yuanyuan.cs.domain.CompensationOrder;
import com.yuanyuan.cs.infrastructure.ApprovalRuleMapper;
import com.yuanyuan.cs.infrastructure.ApprovalRuleRow;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.CompensationMapper;
import com.yuanyuan.cs.infrastructure.CompensationRow;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * 赔付（设计 §3.4）：建单（uk_source 幂等）→ 按 compensation_approval_rule 计算级别（第 1 级创建即通过）→ 审批（第 2 级一人、第 3 级双人复核）
 * → 发放（COUPON 同事务调营销 issueCompensationCoupon，幂等键赔付单号，不传模板即默认赔付券模板；MANUAL_PAYOUT 等财务登记凭证号）。
 * 事件：通过时发 CompensationApproved；首次发放（发券成功或首次打款登记）发 CompensationPaid，每张赔付单只发一次——改人工打款后的登记不重发，
 * 人工打款的 couponId 为空（结算按 couponId / payoutMethod 区分券负债与银行，变更 #131）。
 */
@Service
class CompensationService {

    /** 单笔赔付上限的缺省值；实际取 sys_config {@link #MAX_AMOUNT_KEY}（站点币种，变更 iteration-5 #820）。 */
    static final BigDecimal MAX_AMOUNT = new BigDecimal("10000.00");

    static final String MAX_AMOUNT_KEY = "cs.compensation.max-amount";
    static final String GOODWILL_LIMIT_KEY = "cs.compensation.goodwill-30d-limit";
    static final int COUPON_VALID_DAYS = 365;

    private final CompensationMapper comps;
    private final ApprovalRuleMapper rules;
    private final CaseService cases;
    private final PromotionAdminApi promotions;
    private final ApplicationEventPublisher publisher;
    private final IdGenerator ids;
    private final Clock clock;
    private final SysConfig config;

    CompensationService(
            CompensationMapper comps,
            ApprovalRuleMapper rules,
            CaseService cases,
            PromotionAdminApi promotions,
            ApplicationEventPublisher publisher,
            IdGenerator ids,
            Clock clock,
            SysConfig config) {
        this.config = config;
        this.comps = comps;
        this.rules = rules;
        this.cases = cases;
        this.promotions = promotions;
        this.publisher = publisher;
        this.ids = ids;
        this.clock = clock;
    }

    /** 金额阈值：读运行参数，没配或写错（非数字、负数）用缺省值，不让配置错误挡住赔付。 */
    private BigDecimal threshold(String key, BigDecimal def) {
        try {
            return config.get(key)
                    .map(String::trim)
                    .filter(v -> !v.isEmpty())
                    .map(BigDecimal::new)
                    .filter(v -> v.signum() >= 0)
                    .orElse(def);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---------------------------------------------------------------- 建单

    /**
     * 建赔付单（按来源类型与来源单号幂等，返回已有单号）：金额为正且不超过 cs.compensation.max-amount；投诉判定赔付只能由判定流程建，
     * 来源单号即工单号；挂工单时只能是买家发起的工单，买家与订单取自工单。安抚赔付没有来源单号时用 requestId，并按买家串行化建单。
     *
     * 审批级别按类型、金额、承担方的规则及买家 30 天安抚赔付累计（上限 cs.compensation.goodwill-30d-limit）定；工单记一条赔付备注，
     * 无需审批的直接执行发放。返回赔付单号。
     */
    String create(CreateCompensationCommand cmd) {
        BigDecimal value = checkAmount(cmd);
        Money amount = cmd.amount();
        String reason = CsSupport.require(cmd.reason(), "reason", 500);
        Party party = resolveParty(cmd);
        long userId = party.userId();
        String caseNo = party.caseNo();
        String sourceNo = sourceNo(cmd);
        String aftersaleNo = party.aftersaleNo();
        if (aftersaleNo == null && cmd.sourceType() == CompensationSource.AFTERSALE_ARBITRATION) {
            aftersaleNo = sourceNo;
        }
        CompensationRow existing = comps.findBySource(cmd.sourceType().name(), sourceNo);
        if (existing != null) {
            return existing.compensationNo;
        }
        PayoutMethod method = cmd.payoutMethod() == null ? PayoutMethod.COUPON : cmd.payoutMethod();
        Instant now = clock.instant();
        int level = approvalLevel(cmd, userId, value, now);
        CompensationOrder order = CompensationOrder.create(cmd.operatorId(), level, method);

        CompensationRow r = newRow(cmd, party, aftersaleNo, sourceNo, amount, method, level, reason, now);
        if (comps.insertIgnore(r) == 0) {
            return comps.findBySource(r.sourceType, r.sourceNo).compensationNo;
        }
        r.version = 0;
        r.switchedFromCoupon = 0;
        cases.compensationNote(
                caseNo,
                r.compensationNo + " " + value.toPlainString() + " " + r.currency + " level " + level,
                cmd.operatorId());
        if (order.status() == CompensationStatus.APPROVED) {
            apply(r, order, now);
            approved(r, order, now);
        }
        return r.compensationNo;
    }

    /** 赔付单的买家与关联单号：挂工单时取自工单。 */
    private record Party(long userId, String caseNo, String orderNo, String aftersaleNo) {}

    /** 建单校验第一步：必填字段、投诉判定的来源单号、金额为正且不超过上限；返回金额数值（2 位小数）。 */
    private BigDecimal checkAmount(CreateCompensationCommand cmd) {
        if (cmd.sourceType() == null || cmd.type() == null || cmd.bearer() == null) {
            throw CsSupport.invalid(
                    "sourceType",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationFieldsRequired"));
        }
        if (cmd.sourceType() == CompensationSource.COMPLAINT_RULING
                && (cmd.caseNo() == null || !cmd.caseNo().equals(cmd.sourceNo()))) {
            // 投诉判定附带赔付（迭代 5 切片 5D）：只能由 ComplaintService 在判定时建单，来源单号即投诉工单号
            throw CsSupport.invalid(
                    "sourceNo",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.complaintRulingNeedsCase"));
        }
        Money amount = cmd.amount();
        if (amount == null || !amount.isPositive()) {
            throw CsSupport.invalid(
                    "amount",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationAmountPositive"));
        }
        BigDecimal value = amount.amount(); // Money 已规整为 2 位小数
        if (value.compareTo(threshold(MAX_AMOUNT_KEY, MAX_AMOUNT)) > 0) {
            throw CsSupport.invalid(
                    "amount",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationAmountTooLarge"));
        }
        return value;
    }

    /** 定买家与关联单号：挂工单时只能是买家发起的工单，买家、订单与售后单取自工单；买家必须有效。 */
    private Party resolveParty(CreateCompensationCommand cmd) {
        long userId = cmd.userId();
        String caseNo = CsSupport.emptyToNull(cmd.caseNo());
        String orderNo = CsSupport.emptyToNull(cmd.orderNo());
        String aftersaleNo = null;
        if (caseNo != null) {
            CaseRow c = cases.require(caseNo);
            if (!RequesterType.BUYER.name().equals(c.requesterType) || c.requesterId == 0) {
                throw CsSupport.invalid(
                        "caseNo",
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationBuyerCaseOnly"));
            }
            if (userId != 0 && userId != c.requesterId) {
                throw CsSupport.invalid(
                        "userId",
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationBuyerMismatch"));
            }
            userId = c.requesterId;
            if (orderNo == null) {
                orderNo = CsSupport.emptyToNull(c.orderNo);
            }
            aftersaleNo = CsSupport.emptyToNull(c.aftersaleNo);
            cases.requireCompensable(c);
        }
        if (userId <= 0) {
            throw CsSupport.invalid(
                    "userId", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.userIdRequired"));
        }
        return new Party(userId, caseNo, orderNo, aftersaleNo);
    }

    /** 来源单号：安抚赔付没有来源单号时用 requestId，其他来源必填。 */
    private static String sourceNo(CreateCompensationCommand cmd) {
        String sourceNo = cmd.sourceNo();
        if (sourceNo == null || sourceNo.isBlank()) {
            if (cmd.sourceType() != CompensationSource.GOODWILL) {
                throw CsSupport.invalid(
                        "sourceNo", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.sourceNoRequired"));
            }
            sourceNo = CsSupport.require(cmd.requestId(), "requestId", 64);
        }
        return sourceNo;
    }

    /** 定审批级别：安抚赔付先按买家串行化，再按类型、金额、承担方的规则与 30 天安抚累计计算。 */
    private int approvalLevel(CreateCompensationCommand cmd, long userId, BigDecimal value, Instant now) {
        if (cmd.type() == CompensationType.GOODWILL) {
            // 同一买家的安抚赔付建单串行化：否则并发建单各自读到的 30 天累计都不含对方，审批级别都按低的定（变更 iteration-5 #829）
            comps.lockGoodwill(userId, ldt(now));
        }
        return ApprovalPolicy.level(
                cmd.type(),
                value,
                rules.active(cmd.type().name(), cmd.bearer().name()).stream()
                        .map(r -> new ApprovalPolicy.Rule(r.maxAmount, r.approvalLevel))
                        .toList(),
                comps.goodwillSince(userId, ldt(now.minus(Duration.ofDays(30)))),
                threshold(GOODWILL_LIMIT_KEY, ApprovalPolicy.GOODWILL_30D_LIMIT));
    }

    /** 组装待插入的赔付单行（状态待审批）。 */
    private CompensationRow newRow(
            CreateCompensationCommand cmd,
            Party party,
            String aftersaleNo,
            String sourceNo,
            Money amount,
            PayoutMethod method,
            int level,
            String reason,
            Instant now) {
        BigDecimal value = amount.amount();
        long userId = party.userId();
        String caseNo = party.caseNo();
        String orderNo = party.orderNo();
        CompensationRow r = new CompensationRow();
        r.id = ids.nextId();
        r.compensationNo = "CP" + r.id;
        r.sourceType = cmd.sourceType().name();
        r.sourceNo = sourceNo;
        r.caseNo = blankToEmpty(caseNo);
        r.aftersaleNo = blankToEmpty(aftersaleNo);
        r.orderNo = blankToEmpty(orderNo);
        r.userId = userId;
        r.sellerId = cmd.bearer() == CompensationBearer.PLATFORM ? 0L : cmd.sellerId();
        r.bearer = cmd.bearer().name();
        r.type = cmd.type().name();
        r.baseAmount = cmd.baseAmount() == null ? null : cmd.baseAmount().amount();
        r.multiple = cmd.multiple();
        r.amount = value;
        r.currency = amount.currency().getCurrencyCode();
        r.payoutMethod = method.name();
        r.approvalLevel = level;
        r.status = CompensationStatus.PENDING_APPROVAL.name();
        r.reason = reason;
        r.createdBy = cmd.operatorId();
        r.createdAt = ldt(now);
        r.updatedAt = r.createdAt;
        return r;
    }

    // ---------------------------------------------------------------- 审批与发放

    /**
     * 审批（设计 §3.4 分级审批）：规则在 {@link CompensationOrder}（审批人 ≠ 发起人、额度足够、第 3 级两名不同复核人）。
     * 并发：两名审批人同时操作时按 version 条件更新，后到者影响 0 行抛 COMMON_CONFLICT，不会重复发券；
     * 通过即在同一事务内调营销发赔付券（幂等键 COMP:{赔付单号}），发券失败整单回滚、状态仍为待审批。
     */
    void approve(String compensationNo, boolean approved, String comment, int approverMaxLevel, long operatorId) {
        CompensationRow r = require(compensationNo);
        CompensationOrder order = domain(r);
        Instant now = clock.instant();
        r.approvalComment = CsSupport.optional(comment, "comment", 500);
        if (!approved) {
            order.reject(operatorId, approverMaxLevel);
            apply(r, order, now);
            cases.compensationNote(r.caseNo, r.compensationNo + " rejected", operatorId);
            return;
        }
        boolean done = order.approve(operatorId, approverMaxLevel);
        apply(r, order, now);
        cases.compensationNote(r.caseNo, r.compensationNo + (done ? " approved" : " first review passed"), operatorId);
        if (done) {
            approved(r, order, now);
        }
    }

    /** 通过：发 CompensationApproved；COUPON 立即发券并 PAID。 */
    private void approved(CompensationRow r, CompensationOrder order, Instant now) {
        publisher.publishEvent(new CompensationApproved(
                DomainEvent.newEventId(),
                r.compensationNo,
                now,
                r.compensationNo,
                r.sourceType,
                r.userId,
                CsSupport.money(r.amount, r.currency),
                r.bearer,
                r.payoutMethod,
                bizCodeOf(r)));
        if (order.payoutMethod() == PayoutMethod.COUPON) {
            BuyerCouponApi.CouponView coupon =
                    promotions.issueCompensationCoupon(new PromotionAdminApi.CompensationCouponCommand(
                            r.compensationNo,
                            r.userId,
                            CsSupport.money(r.amount, r.currency),
                            null,
                            COUPON_VALID_DAYS));
            order.markCouponIssued(coupon.couponId());
            r.paidAt = ldt(now);
            apply(r, order, now);
            paid(r, now);
        }
    }

    void registerPayout(String compensationNo, String payoutRef, long operatorId) {
        CompensationRow r = require(compensationNo);
        CompensationOrder order = domain(r);
        String ref = CsSupport.require(payoutRef, "payoutRef", 128);
        if (CompensationStatus.PAID.name().equals(r.status) && ref.equals(r.payoutRef)) {
            return;
        }
        Instant now = clock.instant();
        boolean first = order.registerPayout(ref);
        r.paidAt = ldt(now);
        apply(r, order, now);
        cases.compensationNote(r.caseNo, r.compensationNo + " payout registered", operatorId);
        if (first) {
            paid(r, now);
        }
    }

    private void paid(CompensationRow r, Instant now) {
        boolean coupon = PayoutMethod.COUPON.name().equals(r.payoutMethod);
        publisher.publishEvent(new CompensationPaid(
                DomainEvent.newEventId(),
                r.compensationNo,
                now,
                r.compensationNo,
                r.sourceType,
                r.sourceNo,
                CsSupport.emptyToNull(r.caseNo),
                CsSupport.emptyToNull(r.aftersaleNo),
                CsSupport.emptyToNull(r.orderNo),
                r.userId,
                r.sellerId,
                r.bearer,
                r.type,
                CsSupport.money(r.amount, r.currency),
                r.payoutMethod,
                coupon ? r.couponId : null,
                bizCodeOf(r)));
    }

    /**
     * 赔付单的业务身份（平台 SPI 计划 A6，变更 platform-spi #51）：有订单号按订单查交易；没有时取所属工单的身份；
     * 都没有（与订单无关的安抚赔付）为空串。只放进事件，不落赔付单表。
     */
    String bizCodeOf(CompensationRow r) {
        String code = cases.bizCodeOf(r.orderNo, null);
        if (code.isEmpty() && r.caseNo != null && !r.caseNo.isBlank()) {
            CaseRow c = cases.find(r.caseNo);
            code = c == null || c.bizCode == null ? "" : c.bizCode;
        }
        return code;
    }

    /** 买家：未使用的赔付券改人工打款（先确认券可用、作废，再转 PENDING_PAYOUT；不重发 CompensationPaid）。 */
    void switchToManual(String requestId, long buyerId, String compensationNo) {
        CompensationRow r = require(compensationNo);
        if (r.userId != buyerId) {
            throw new BizException(CsError.CS_COMPENSATION_NOT_FOUND);
        }
        if (r.switchedFromCoupon != null && r.switchedFromCoupon == 1) {
            return; // 幂等：已改过
        }
        CompensationOrder order = domain(r);
        if (!couponPaid(r)) {
            throw new BizException(CsError.CS_COMPENSATION_SWITCH_DENIED);
        }
        Instant now = clock.instant();
        if (!couponUnused(findCoupon(buyerId, r.couponId), now)) {
            throw new BizException(CsError.CS_COMPENSATION_SWITCH_DENIED);
        }
        try {
            promotions.voidCoupon(null, r.couponId, "SWITCH_TO_MANUAL:" + r.compensationNo, buyerId);
        } catch (BizException e) {
            throw new BizException(CsError.CS_COMPENSATION_SWITCH_DENIED);
        }
        order.switchToManual();
        apply(r, order, now);
        cases.compensationNote(
                r.caseNo,
                r.compensationNo + " switched to manual payout" + (requestId == null ? "" : " (" + requestId + ")"),
                0);
    }

    /** 改人工打款的单据条件（展示与执行共用，变更 iteration-5 #832）：已发放、发的是券、券号在、还没改过。 */
    static boolean couponPaid(CompensationRow r) {
        return CompensationStatus.PAID.name().equals(r.status)
                && PayoutMethod.COUPON.name().equals(r.payoutMethod)
                && r.couponId != null
                && !(r.switchedFromCoupon != null && r.switchedFromCoupon == 1);
    }

    /** 改人工打款的券条件（展示与执行共用）：券还在、可用、没过期。 */
    static boolean couponUnused(BuyerCouponApi.CouponView c, Instant now) {
        return c != null
                && c.status() == CouponStatus.AVAILABLE
                && (c.validTo() == null || c.validTo().isAfter(now));
    }

    /**
     * 买家这些赔付单里现在可以改人工打款的单号（变更 iteration-5 #832）。判定与 {@link #switchToManual} 用同一组条件，
     * 买家端按它显示按钮：原来接口层只看“已发放 + 券”，券已用或过期时按钮还在、点了报错。
     * 没有候选时不查券；有候选时只翻一遍买家的券。
     */
    Set<String> switchable(long buyerId, Collection<String> compensationNos) {
        List<CompensationRow> candidates = compensationNos.stream()
                .distinct()
                .map(comps::findByNo)
                .filter(r -> r != null && r.userId == buyerId && couponPaid(r))
                .toList();
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Set<Long> wanted = candidates.stream().map(r -> r.couponId).collect(Collectors.toSet());
        Map<Long, BuyerCouponApi.CouponView> coupons = new HashMap<>();
        for (int page = 1; page <= 2000 / PageQuery.MAX_SIZE && coupons.size() < wanted.size(); page++) {
            PageResult<BuyerCouponApi.CouponView> p =
                    promotions.listCoupons(null, buyerId, null, new PageQuery(page, PageQuery.MAX_SIZE));
            for (BuyerCouponApi.CouponView c : p.items()) {
                if (c.couponId() != null && wanted.contains(c.couponId())) {
                    coupons.put(c.couponId(), c);
                }
            }
            if ((long) page * PageQuery.MAX_SIZE >= p.total()) {
                break;
            }
        }
        Instant now = clock.instant();
        return candidates.stream()
                .filter(r -> couponUnused(coupons.get(r.couponId), now))
                .map(r -> r.compensationNo)
                .collect(Collectors.toSet());
    }

    private BuyerCouponApi.CouponView findCoupon(long buyerId, long couponId) {
        // 最多翻 2000 张券（PageQuery 上限由 200 改为 100 后页数随之加倍，扫描范围不变）
        for (int page = 1; page <= 2000 / PageQuery.MAX_SIZE; page++) {
            PageResult<BuyerCouponApi.CouponView> p =
                    promotions.listCoupons(null, buyerId, null, new PageQuery(page, PageQuery.MAX_SIZE));
            for (BuyerCouponApi.CouponView c : p.items()) {
                if (c.couponId() != null && c.couponId() == couponId) {
                    return c;
                }
            }
            if ((long) page * PageQuery.MAX_SIZE >= p.total()) {
                break;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 查询

    CompensationRow require(String compensationNo) {
        CompensationRow r = compensationNo == null ? null : comps.findByNo(compensationNo);
        if (r == null) {
            throw new BizException(CsError.CS_COMPENSATION_NOT_FOUND);
        }
        return r;
    }

    CompensationView get(String compensationNo) {
        return CsSupport.compensation(require(compensationNo));
    }

    List<CompensationView> byCase(String caseNo) {
        return comps
                .selectList(new QueryWrapper<CompensationRow>()
                        .eq("case_no", caseNo)
                        .orderByDesc("created_at"))
                .stream()
                .map(CsSupport::compensation)
                .toList();
    }

    List<CompensationView> byUser(long userId, String caseNo) {
        return comps
                .selectList(new QueryWrapper<CompensationRow>()
                        .eq("user_id", userId)
                        .eq(caseNo != null && !caseNo.isBlank(), "case_no", caseNo)
                        .orderByDesc("created_at")
                        .last("LIMIT 200"))
                .stream()
                .map(CsSupport::compensation)
                .toList();
    }

    PageResult<CompensationView> list(CompensationQuery q) {
        PageQuery page = q.page() == null ? new PageQuery(1, 20) : q.page();
        QueryWrapper<CompensationRow> w = new QueryWrapper<CompensationRow>()
                .eq(
                        q.status() != null,
                        "status",
                        q.status() == null ? null : q.status().name())
                .eq(
                        q.sourceType() != null,
                        "source_type",
                        q.sourceType() == null ? null : q.sourceType().name())
                .eq(
                        q.bearer() != null,
                        "bearer",
                        q.bearer() == null ? null : q.bearer().name())
                .eq(q.userId() != null, "user_id", q.userId())
                .eq(q.orderNo() != null && !q.orderNo().isBlank(), "order_no", q.orderNo())
                .ge(q.createdFrom() != null, "created_at", ldt(q.createdFrom()))
                .lt(q.createdTo() != null, "created_at", ldt(q.createdTo()));
        long total = comps.selectCount(w);
        List<CompensationRow> rows =
                comps.selectList(w.orderByDesc("created_at").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(CsSupport::compensation).toList(), total, page);
    }

    List<ApprovalRuleDto> listRules() {
        return rules.allActive().stream()
                .filter(r -> CompensationBearer.PLATFORM.name().equals(r.bearer))
                .map(r -> new ApprovalRuleDto(
                        CompensationType.valueOf(r.type),
                        r.approvalLevel,
                        CsSupport.money(r.maxAmount, SiteContext.currencyCode()),
                        r.approverRole))
                .toList();
    }

    /** 替换某类型的阈值（两种出资方同一套）；双人复核由调用方完成。 */
    void saveRules(List<ApprovalRuleDto> dtos, long operatorId) {
        if (dtos == null || dtos.isEmpty()) {
            throw CsSupport.invalid(
                    "rules", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.rulesRequired"));
        }
        Instant now = clock.instant();
        for (CompensationType type :
                dtos.stream().map(ApprovalRuleDto::type).distinct().toList()) {
            if (type == null) {
                throw CsSupport.invalid(
                        "type", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.typeRequired"));
            }
            rules.disableType(type.name(), operatorId, ldt(now));
        }
        for (ApprovalRuleDto d : dtos) {
            if (d.level() < 1
                    || d.level() > 3
                    || d.maxAmount() == null
                    || !d.maxAmount().isPositive()) {
                throw CsSupport.invalid(
                        "rules", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.compensationRuleLevel"));
            }
            for (CompensationBearer b : CompensationBearer.values()) {
                ApprovalRuleRow row = new ApprovalRuleRow();
                row.id = ids.nextId();
                row.type = d.type().name();
                row.bearer = b.name();
                row.maxAmount = d.maxAmount().amount();
                row.approvalLevel = d.level();
                row.approverRole = d.approverRole() == null ? "" : d.approverRole();
                row.status = "ACTIVE";
                row.updatedBy = operatorId;
                row.updatedAt = ldt(now);
                rules.insert(row);
            }
        }
    }

    // ---------------------------------------------------------------- 内部

    private static CompensationOrder domain(CompensationRow r) {
        return new CompensationOrder(
                r.createdBy,
                r.approvalLevel,
                CompensationStatus.valueOf(r.status),
                PayoutMethod.valueOf(r.payoutMethod),
                r.approvedBy,
                r.secondApprovedBy,
                r.couponId,
                r.payoutRef,
                r.switchedFromCoupon != null && r.switchedFromCoupon == 1);
    }

    private void apply(CompensationRow r, CompensationOrder o, Instant now) {
        r.status = o.status().name();
        r.payoutMethod = o.payoutMethod().name();
        r.approvedBy = o.approvedBy();
        r.secondApprovedBy = o.secondApprovedBy();
        r.couponId = o.couponId();
        r.payoutRef = o.payoutRef();
        r.switchedFromCoupon = o.switchedFromCoupon() ? 1 : 0;
        r.updatedAt = ldt(now);
        if (comps.updateGuarded(r) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        r.version = r.version + 1;
    }
}
