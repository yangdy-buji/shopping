package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.common.job.JobDeadlineSupport;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.DelayNoticeResponded;
import com.yuanyuan.events.fulfillment.DelayNoticeSent;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.ShipDeadlineAlert;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.events.fulfillment.ShipmentDelayed;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayLinkLine;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayLinkView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.DelayNoticeView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.RespondDelayCommand;
import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DelayResponse;
import com.yuanyuan.fulfillment.api.DelayResponseSource;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.RegisterShipByCommand;
import com.yuanyuan.fulfillment.domain.DelayNoticeStatus;
import com.yuanyuan.fulfillment.domain.DelayPolicy;
import com.yuanyuan.fulfillment.domain.DelayResponsePolicy;
import com.yuanyuan.fulfillment.infrastructure.DelayNoticeMapper;
import com.yuanyuan.fulfillment.infrastructure.DelayNoticeRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 发货时效承诺与延迟（FTC 邮购规则，履约“发货时效承诺与延迟”；任务登记：ShipOverdueJob / ShipDelayConsentJob）：
 * <ul>
 *   <li>截止前 24 小时提醒仓库或商家（告警日志，每个期限一次）</li>
 *   <li>current_ship_by 前 12 小时（fulfillment.ftc.notice-lead）仍未发出：发 ShipmentDelayed；登记延迟通知（delivery_delay_notice，seq 递增）并发 DelayNoticeSent（通知模块发邮件）；
 *       当前期限顺延到新预计发货日当天结束。待回复期间不再重复通知</li>
 *   <li>二次及以后的延迟：提前 fulfillment.ftc.renewed-notice-lead（默认 3 天，不超过上次通知到期限的一半）发出，截止 = 旧期限（变更 iteration-5 #170）</li>
 *   <li>回复（登录态或邮件签名链接）：CONSENT → EXPRESS；CANCEL → DECLINED 并发 ShipmentCancelRequired(BUYER_DECLINED)；到截止未回复：可视为同意的 → DEEMED，
 *       须明确同意的 → 发 ShipmentCancelRequired(DELAY_NOT_CONSENTED)（售后建系统未发货仅退款并拦截）。可否回复只由 DelayResponsePolicy 判定</li>
 *   <li>商家配送：超期置 overdue_flag；超原承诺 5 天（fulfillment.seller-overdue-cancel-days）仍未发货发 ShipmentCancelRequired(SELLER_OVERDUE)</li>
 * </ul>
 * 中国站（cn-#166）：不自动顺延。截止前 24 小时与超期时各发一次 ShipDeadlineAlert（运营邮件）；只有登记了新的预计发货日才通知买家并顺延，之后的回复与取消同上。
 */
@Component
class DelayService {

    private static final Logger log = LoggerFactory.getLogger(DelayService.class);
    /** 邮件签名链接的令牌用途（主题 = 发货单号.seq，不含个人信息）。 */
    static final String LINK_PURPOSE = "ftc-delay-response";
    /** 令牌在新发货日之后再保留的时间：过了回复截止仍要能打开看结果，发货前也可能取消；能否操作由 DelayResponsePolicy 判定。 */
    private static final Duration LINK_GRACE = Duration.ofDays(30);

    private final FulfillmentStore s;
    private final DelayNoticeMapper notices;
    private final TransactionTemplate tx;
    private final SecurityKeys keys;

    DelayService(FulfillmentStore s, DelayNoticeMapper notices, TransactionTemplate tx, SecurityKeys keys) {
        this.s = s;
        this.notices = notices;
        this.tx = tx;
        this.keys = keys;
    }

    /** ShipOverdueJob：提醒、超期延迟通知与商家配送超期取消。返回发出的延迟通知数。 */
    int scanOverdue(int limit) {
        Instant now = s.now();
        boolean china = SiteContext.chinaSite();
        FulfillmentStore.eachIsolated(
                FulfillmentJobs.SHIP_OVERDUE,
                s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                        .in("status", FulfillmentStore.UNSHIPPED)
                        .eq("ship_reminded", 0)
                        .le("current_ship_by", s.ldt(now.plus(Duration.ofHours(24))))
                        .gt("current_ship_by", s.ldt(now))
                        .last("LIMIT %d".formatted(limit))),
                d -> d.deliveryNo,
                d -> {
                    log.warn("ALERT ship-by due within 24h: delivery={} deliveryBy={}", d.deliveryNo, d.deliveryBy);
                    if (china) {
                        alertOnce(d, "ship_reminded", false);
                        return;
                    }
                    s.deliveries.update(
                            null,
                            new UpdateWrapper<DeliveryOrderRow>()
                                    .set("ship_reminded", 1)
                                    .eq("delivery_no", d.deliveryNo));
                });
        if (china) {
            FulfillmentStore.eachIsolated(
                    FulfillmentJobs.SHIP_OVERDUE,
                    s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                            .in("status", FulfillmentStore.UNSHIPPED)
                            .eq("overdue_flag", 0)
                            .le("current_ship_by", s.ldt(now))
                            .orderByAsc("current_ship_by")
                            .last("LIMIT %d".formatted(limit))),
                    d -> d.deliveryNo,
                    d -> alertOnce(d, "overdue_flag", true));
        }
        // 逐条隔离：一张发货单出错不能挡住其后的 FTC 延迟通知（通知迟发即违反“期限前通知”）
        AtomicInteger sent = new AtomicInteger();
        FulfillmentStore.eachIsolated(
                FulfillmentJobs.SHIP_OVERDUE,
                s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                        .in("status", FulfillmentStore.UNSHIPPED)
                        // 候选按各自可能的最大提前量取，精确判定在 sendNotice（二次通知提前量另有上限）
                        .and(w -> w.nested(
                                        x -> x.eq("delay_seq", 0).le("current_ship_by", s.ldt(now.plus(noticeLead()))))
                                .or(x -> x.gt("delay_seq", 0).le("current_ship_by", s.ldt(now.plus(renewedLead())))))
                        .notIn(
                                "delay_notice_status",
                                FulfillmentStore.names(DelayNoticeStatus.SENT, DelayNoticeStatus.CANCELLED))
                        .gt(china, "registered_new_ship_by", s.today())
                        .orderByAsc("current_ship_by")
                        .last("LIMIT %d".formatted(limit))),
                d -> d.deliveryNo,
                d -> {
                    if (Boolean.TRUE.equals(tx.execute(t -> sendNotice(d.deliveryNo)))) {
                        sent.incrementAndGet();
                    }
                });
        int cancelDays = s.config.getInt("fulfillment.seller-overdue-cancel-days", 5);
        FulfillmentStore.eachIsolated(
                FulfillmentJobs.SHIP_OVERDUE,
                s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                        .eq("delivery_by", DeliveryBy.SELLER.name())
                        .in("status", FulfillmentStore.UNSHIPPED)
                        .ne("delay_notice_status", DelayNoticeStatus.CANCELLED.name())
                        .le("promised_ship_by", s.ldt(now.minus(Duration.ofDays(cancelDays))))
                        .last("LIMIT %d".formatted(limit))),
                d -> d.deliveryNo,
                d -> tx.executeWithoutResult(t -> cancel(s.deliveryForUpdate(d.deliveryNo), "SELLER_OVERDUE")));
        return sent.get();
    }

    /** 置标记并发一次运营提醒；标记已被别处置过、已发货或期限已变的不发。 */
    private void alertOnce(DeliveryOrderRow d, String flag, boolean overdue) {
        tx.executeWithoutResult(t -> {
            int u = s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set(flag, 1)
                            .eq("delivery_no", d.deliveryNo)
                            .eq(flag, 0)
                            .eq("current_ship_by", d.currentShipBy)
                            .in("status", FulfillmentStore.UNSHIPPED));
            if (u == 0) {
                return;
            }
            s.publish(new ShipDeadlineAlert(
                    DomainEvent.newEventId(),
                    d.deliveryNo,
                    s.now(),
                    d.orderNo,
                    d.sellerId,
                    d.deliveryNo,
                    FulfillmentStore.instant(d.currentShipBy),
                    overdue,
                    s.bizCodeOfDelivery(d)));
        });
    }

    /** 中国站不自动顺延：没有登记今天之后的新预计发货日就不通知买家。 */
    private boolean awaitingNewDate(DeliveryOrderRow d) {
        return SiteContext.chinaSite() && (d.registeredNewShipBy == null || !d.registeredNewShipBy.isAfter(s.today()));
    }

    /**
     * 延迟通知在当前期限前多久发出（sys_config fulfillment.ftc.notice-lead，默认 12 小时）：FTC 邮购规则要求在承诺期限前通知，
     * 任务每 10 分钟扫描，提前量保证通知落在期限之内（设计“最迟在 current_ship_by 当天”，变更 #50）。
     */
    private Duration noticeLead() {
        return s.config.getDuration("fulfillment.ftc.notice-lead", Duration.ofHours(12));
    }

    /** 二次及以后通知的提前量（sys_config fulfillment.ftc.renewed-notice-lead，默认 3 天）：截止就是旧期限，要给买家留回复时间。 */
    private Duration renewedLead() {
        return s.config.getDuration("fulfillment.ftc.renewed-notice-lead", Duration.ofDays(3));
    }

    private Duration leadFor(DeliveryOrderRow d) {
        if (d.delaySeq == 0) {
            return noticeLead();
        }
        DelayNoticeRow last = notices.selectOne(new QueryWrapper<DelayNoticeRow>()
                .eq("delivery_no", d.deliveryNo)
                .eq("seq", d.delaySeq));
        return last == null
                ? noticeLead()
                : DelayPolicy.renewedLead(
                        renewedLead(),
                        FulfillmentStore.instant(last.sentAt),
                        FulfillmentStore.instant(d.currentShipBy));
    }

    /**
     * 发一次 FTC 延迟通知（锁发货单；未发货、本轮未发过且已到提前量时才发）：新的应发日取登记的日期或按缺省延迟天数推后，
     * 按第几次延迟与是否超过承诺判定是否需要买家同意及答复截止；写通知记录，发货单记延迟次数、新的应发日并清空上一次的同意，
     * 商家配送的同时记逾期。发布 ShipmentDelayed 与带签名链接的 DelayNoticeSent。续发通知晚于原应发日时记告警。
     */
    private boolean sendNotice(String deliveryNo) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        Instant now = s.now();
        if (!FulfillmentStore.UNSHIPPED.contains(d.status)
                || DelayNoticeStatus.SENT.name().equals(d.delayNoticeStatus)
                || DelayNoticeStatus.CANCELLED.name().equals(d.delayNoticeStatus)
                || awaitingNewDate(d)
                || FulfillmentStore.instant(d.currentShipBy).isAfter(now.plus(leadFor(d)))) {
            return false;
        }
        NoticePlan plan = planNotice(d, now);
        recordNotice(d, plan, now);
        publishNotice(d, plan, now);
        return true;
    }

    /** 一次延迟通知的判定结果：第几次、是否商家配送、新的应发日、原承诺发货时间、是否须买家同意、答复截止。 */
    private record NoticePlan(
            int seq,
            boolean seller,
            LocalDate newShipBy,
            Instant promised,
            boolean consentRequired,
            Instant deadline) {}

    /** 定新的应发日（登记的日期或按缺省延迟天数推后）、是否须买家同意与答复截止；续发通知晚于原应发日时记告警。 */
    private NoticePlan planNotice(DeliveryOrderRow d, Instant now) {
        int seq = d.delaySeq + 1;
        boolean seller = d.deliveryBy == DeliveryBy.SELLER;
        int defaultDays = seller
                ? s.config.getInt("fulfillment.ftc.seller-default-delay-days", 5)
                : s.config.getInt("fulfillment.ftc.default-delay-days", 7);
        LocalDate newShipBy = DelayPolicy.newShipBy(
                d.registeredNewShipBy, FulfillmentStore.instant(d.currentShipBy), defaultDays, s.today());
        Instant promised = FulfillmentStore.instant(d.promisedShipBy);
        boolean consentRequired = DelayPolicy.consentRequired(seq, newShipBy, promised);
        Duration window = s.config.getDuration("fulfillment.ftc.reply-window", Duration.ofDays(3));
        Instant oldShipBy = FulfillmentStore.instant(d.currentShipBy);
        Instant deadline = DelayPolicy.consentDeadline(now, window, consentRequired, newShipBy, seq, oldShipBy);
        if (seq > 1 && DelayPolicy.renewedNoticeLate(now, oldShipBy)) {
            log.warn("ALERT renewed delay notice sent late, reply window used: delivery={} seq={}", d.deliveryNo, seq);
        }
        return new NoticePlan(seq, seller, newShipBy, promised, consentRequired, deadline);
    }

    /** 写通知记录；发货单记延迟次数、新的应发日并清空上一次的同意，商家配送的同时记逾期。 */
    private void recordNotice(DeliveryOrderRow d, NoticePlan plan, Instant now) {
        int seq = plan.seq();
        LocalDate newShipBy = plan.newShipBy();
        Instant deadline = plan.deadline();
        DelayNoticeRow n = new DelayNoticeRow();
        n.id = s.ids.nextId();
        n.deliveryNo = d.deliveryNo;
        n.orderNo = d.orderNo;
        n.buyerId = d.buyerId;
        n.seq = seq;
        n.originalShipBy = d.currentShipBy;
        n.newShipBy = newShipBy;
        n.consentRequired = plan.consentRequired();
        n.consentDeadlineAt = s.ldt(deadline);
        n.sentAt = s.ldt(now);
        n.channel = "EMAIL";
        notices.insert(n);
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("delay_seq", seq)
                        .set("delay_notice_status", DelayNoticeStatus.SENT.name())
                        .set("delay_consent", DelayConsent.NONE.name()) // 上一次的同意不覆盖这一次
                        .set("consent_deadline_at", s.ldt(deadline))
                        .set("current_ship_by", s.ldt(DelayPolicy.endOfDay(newShipBy)))
                        .set("registered_new_ship_by", null)
                        .set("ship_reminded", 0)
                        .set(plan.seller(), "overdue_flag", 1)
                        // 中国站平台配送：换了新期限，到期要能再提醒一次
                        .set(!plan.seller() && SiteContext.chinaSite(), "overdue_flag", 0)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo));
    }

    /** 发布 ShipmentDelayed 与带签名答复链接的 DelayNoticeSent（原应发日取发货单行上更新前的值）。 */
    private void publishNotice(DeliveryOrderRow d, NoticePlan plan, Instant now) {
        int seq = plan.seq();
        LocalDate newShipBy = plan.newShipBy();
        s.publish(new ShipmentDelayed(
                DomainEvent.newEventId(),
                d.deliveryNo,
                now,
                d.orderNo,
                d.buyerId,
                d.sellerId,
                d.deliveryNo,
                plan.promised(),
                newShipBy,
                d.deliveryBy,
                s.bizCodeOfDelivery(d)));
        s.publish(new DelayNoticeSent(
                DomainEvent.newEventId(),
                d.deliveryNo,
                now,
                d.orderNo,
                d.buyerId,
                d.deliveryNo,
                seq,
                LocalDate.ofInstant(FulfillmentStore.instant(d.currentShipBy), DelayPolicy.BUSINESS_ZONE),
                newShipBy,
                plan.consentRequired(),
                plan.deadline(),
                SignedTokens.issue(
                        keys.hmacKey(),
                        LINK_PURPOSE,
                        d.deliveryNo + "." + seq,
                        DelayPolicy.endOfDay(newShipBy).plus(LINK_GRACE)),
                s.bizCodeOfDelivery(d)));
    }

    /** ShipDelayConsentJob：到截止仍未回复的通知——可视为同意的记 DEEMED，须明确同意的自动取消。 */
    static String unshippedSql() {
        return FulfillmentStore.UNSHIPPED.stream().map(x -> "'" + x + "'").collect(Collectors.joining(", "));
    }

    /** 大盘按单重放（变更 iteration-5 #533）：与 scanOverdue 同一个 sendNotice，未到提前量不发，已通知不重发。 */
    JobDeadlineSupport.ReplayOutcome replayNotice(String deliveryNo) {
        DeliveryOrderRow d = s.deliveries.selectOne(new QueryWrapper<DeliveryOrderRow>().eq("delivery_no", deliveryNo));
        if (d == null) {
            return JobDeadlineSupport.ReplayOutcome.NOT_FOUND;
        }
        if (!FulfillmentStore.UNSHIPPED.contains(d.status)) {
            return JobDeadlineSupport.ReplayOutcome.ALREADY_DONE;
        }
        return Boolean.TRUE.equals(tx.execute(t -> sendNotice(deliveryNo)))
                ? JobDeadlineSupport.ReplayOutcome.EXECUTED
                : JobDeadlineSupport.ReplayOutcome.NOT_DUE;
    }

    /** 大盘按单重放（变更 iteration-5 #533）：与 resolveExpired 同一个 resolve；只处理这张发货单已过回复截止的通知。 */
    JobDeadlineSupport.ReplayOutcome replayConsent(String deliveryNo) {
        List<DelayNoticeRow> all = notices.selectList(new QueryWrapper<DelayNoticeRow>().eq("delivery_no", deliveryNo));
        if (all.isEmpty()) {
            return JobDeadlineSupport.ReplayOutcome.NOT_FOUND;
        }
        LocalDateTime now = s.nowLdt();
        List<DelayNoticeRow> due = all.stream()
                .filter(n -> n.response == null && n.consentDeadlineAt != null && !n.consentDeadlineAt.isAfter(now))
                .toList();
        if (due.isEmpty()) {
            return all.stream().allMatch(n -> n.response != null)
                    ? JobDeadlineSupport.ReplayOutcome.ALREADY_DONE
                    : JobDeadlineSupport.ReplayOutcome.NOT_DUE;
        }
        due.forEach(n -> tx.executeWithoutResult(t -> resolve(n)));
        return JobDeadlineSupport.ReplayOutcome.EXECUTED;
    }

    int resolveExpired(int limit) {
        List<DelayNoticeRow> due = notices.selectList(new QueryWrapper<DelayNoticeRow>()
                .isNull("response")
                .le("consent_deadline_at", s.nowLdt())
                .orderByAsc("consent_deadline_at")
                .last("LIMIT %d".formatted(limit)));
        FulfillmentStore.eachIsolated(
                FulfillmentJobs.DELAY_CONSENT,
                due,
                n -> n.deliveryNo + "#" + n.seq,
                n -> tx.executeWithoutResult(t -> resolve(n)));
        return due.size();
    }

    private void resolve(DelayNoticeRow n) {
        DeliveryOrderRow d = s.deliveryForUpdate(n.deliveryNo);
        // 已进入取消（如商家配送超期）的不再视为同意，否则会覆盖 CANCELLED 状态
        boolean open = n.seq.equals(d.delaySeq)
                && FulfillmentStore.UNSHIPPED.contains(d.status)
                && !DelayNoticeStatus.CANCELLED.name().equals(d.delayNoticeStatus);
        String response = open && !Boolean.TRUE.equals(n.consentRequired) ? "DEEMED" : "EXPIRED";
        int u = notices.update(
                null,
                new UpdateWrapper<DelayNoticeRow>()
                        .set("response", response)
                        .set("responded_at", s.nowLdt())
                        .set("response_source", DelayResponseSource.SYSTEM.name())
                        .eq("id", n.id)
                        .isNull("response"));
        if (u == 0 || !open) {
            return;
        }
        if ("DEEMED".equals(response)) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("delay_consent", DelayConsent.DEEMED.name())
                            .set("delay_notice_status", DelayNoticeStatus.BUYER_AGREED.name())
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", d.deliveryNo));
            s.publish(new DelayNoticeResponded(
                    DomainEvent.newEventId(),
                    d.deliveryNo,
                    s.now(),
                    d.orderNo,
                    d.buyerId,
                    d.deliveryNo,
                    n.seq,
                    "DEEMED",
                    s.now(),
                    s.bizCodeOfDelivery(d)));
        } else {
            cancel(d, "DELAY_NOT_CONSENTED");
        }
    }

    @Transactional
    DelayNoticeView respond(RespondDelayCommand cmd) {
        if (cmd == null || cmd.response() == null || cmd.deliveryNo() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        DeliveryOrderRow d = s.deliveryForUpdate(cmd.deliveryNo());
        if (d.buyerId != cmd.buyerId()) {
            throw new BizException(FulfillmentError.FUL_DELIVERY_NOT_FOUND);
        }
        DelayNoticeRow n = notices.selectOne(new QueryWrapper<DelayNoticeRow>()
                .eq("delivery_no", cmd.deliveryNo())
                .eq("seq", cmd.seq()));
        if (n == null) {
            throw new BizException(FulfillmentError.FUL_DELAY_NOTICE_NOT_FOUND);
        }
        return apply(d, n, cmd.response(), DelayResponseSource.BUYER_LOGIN);
    }

    /** 签名链接落地页：只读，打开不会改变任何状态（邮件扫描器会预取链接）。 */
    DelayLinkView viewByToken(String token) {
        LinkTarget t = parse(token);
        DelayNoticeRow n = linkNotice(t);
        return linkView(view(n, s.delivery(t.deliveryNo())), n);
    }

    @Transactional
    DelayLinkView respondByToken(String token, DelayResponse response) {
        if (response == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        LinkTarget t = parse(token);
        DeliveryOrderRow d = s.deliveryForUpdate(t.deliveryNo());
        DelayNoticeRow n = linkNotice(t);
        return linkView(apply(d, n, response, DelayResponseSource.EMAIL_LINK), n);
    }

    private record LinkTarget(String deliveryNo, int seq) {}

    private LinkTarget parse(String token) {
        Optional<String> subject = SignedTokens.verify(keys.hmacKey(), LINK_PURPOSE, token, s.now());
        if (subject.isEmpty()) {
            throw new BizException(FulfillmentError.FUL_DELAY_LINK_INVALID);
        }
        int dot = subject.get().lastIndexOf('.');
        try {
            return new LinkTarget(
                    subject.get().substring(0, dot),
                    Integer.parseInt(subject.get().substring(dot + 1)));
        } catch (RuntimeException e) {
            throw new BizException(FulfillmentError.FUL_DELAY_LINK_INVALID);
        }
    }

    private DelayNoticeRow linkNotice(LinkTarget t) {
        DelayNoticeRow n = notices.selectOne(new QueryWrapper<DelayNoticeRow>()
                .eq("delivery_no", t.deliveryNo())
                .eq("seq", t.seq()));
        if (n == null) {
            throw new BizException(FulfillmentError.FUL_DELAY_LINK_INVALID);
        }
        return n;
    }

    private DelayLinkView linkView(DelayNoticeView v, DelayNoticeRow n) {
        return new DelayLinkView(
                n.orderNo,
                v,
                s.items(n.deliveryNo).stream()
                        .map(i -> new DelayLinkLine(i.title, i.quantity))
                        .toList());
    }

    /** 回复的唯一执行入口（登录态与签名链接共用）；调用方已锁住发货单。 */
    private DelayNoticeView apply(
            DeliveryOrderRow d, DelayNoticeRow n, DelayResponse wantedResponse, DelayResponseSource source) {
        String wanted = wantedResponse.name();
        if (wanted.equals(n.response)) {
            return view(n, d);
        }
        DelayResponsePolicy.Facts facts = facts(n, d);
        boolean allowed = wantedResponse == DelayResponse.CONSENT
                ? DelayResponsePolicy.canConsent(facts)
                : DelayResponsePolicy.canCancel(facts);
        if (!allowed) {
            throw new BizException(FulfillmentError.FUL_DELAY_RESPONSE_CLOSED);
        }
        UpdateWrapper<DelayNoticeRow> update = new UpdateWrapper<DelayNoticeRow>()
                .set("response", wanted)
                .set("responded_at", s.nowLdt())
                .set("response_source", source.name())
                .eq("id", n.id);
        if (n.response == null) {
            update.isNull("response");
        } else {
            update.eq("response", n.response);
        }
        if (notices.update(null, update) == 0) {
            throw new BizException(FulfillmentError.FUL_DELAY_RESPONSE_CLOSED);
        }
        if (wantedResponse == DelayResponse.CONSENT) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("delay_consent", DelayConsent.EXPRESS.name())
                            .set("delay_notice_status", DelayNoticeStatus.BUYER_AGREED.name())
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", d.deliveryNo));
        } else {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("delay_consent", DelayConsent.DECLINED.name())
                            .eq("delivery_no", d.deliveryNo));
            cancel(s.delivery(d.deliveryNo), "BUYER_DECLINED");
        }
        s.publish(new DelayNoticeResponded(
                DomainEvent.newEventId(),
                d.deliveryNo,
                s.now(),
                d.orderNo,
                d.buyerId,
                d.deliveryNo,
                n.seq,
                wanted,
                s.now(),
                s.bizCodeOfDelivery(d)));
        return view(notices.selectById(n.id), s.delivery(d.deliveryNo));
    }

    /** 发 ShipmentCancelRequired（售后建系统未发货仅退款并调 interceptDelivery），只发一次。 */
    private void cancel(DeliveryOrderRow d, String reason) {
        int u = s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("delay_notice_status", DelayNoticeStatus.CANCELLED.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("delivery_no", d.deliveryNo)
                        .ne("delay_notice_status", DelayNoticeStatus.CANCELLED.name()));
        if (u == 0) {
            return;
        }
        s.publish(new ShipmentCancelRequired(
                DomainEvent.newEventId(),
                d.deliveryNo,
                s.now(),
                d.orderNo,
                d.buyerId,
                d.deliveryNo,
                s.items(d.deliveryNo).stream()
                        .filter(i -> FulfillmentStore.remaining(i).signum() > 0)
                        .map(i -> new LineQuantity(i.itemId, new Quantity(FulfillmentStore.remaining(i))))
                        .toList(),
                reason,
                s.bizCodeOfDelivery(d)));
    }

    @Transactional
    void register(RegisterShipByCommand cmd) {
        DeliveryOrderRow d = s.ownedDelivery(cmd.sellerId(), cmd.deliveryNo());
        if (!FulfillmentStore.UNSHIPPED.contains(d.status)) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        LocalDate current = LocalDate.ofInstant(FulfillmentStore.instant(d.currentShipBy), DelayPolicy.BUSINESS_ZONE);
        if (cmd.newShipBy() != null && !cmd.newShipBy().isAfter(current)) {
            throw new BizException(FulfillmentError.FUL_SHIP_BY_INVALID);
        }
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("registered_new_ship_by", cmd.newShipBy())
                        .set("updated_at", s.nowLdt())
                        .eq("delivery_no", d.deliveryNo));
    }

    /**
     * 供应链回报的延迟（平台 SPI S6 步骤 6，评审页 B8）：采购单缺货（PurchaseOrderFailed OUT_OF_STOCK / NO_SOURCE）或超期（PurchaseOrderDelayed）时
     * 登记新预计发货日，与商家登记（{@link #register}）写同一字段 registered_new_ship_by，随后由 ShipOverdueJob 在提前量内发 ShipmentDelayed 与
     * DelayNoticeSent，买家回复与二次延迟沿用现有流程。供应商没给日期时按 fulfillment.ftc.default-delay-days 从当前期限顺延（与发通知时的缺省同一口径），
     * 让登记可见。已发货、新日期不晚于当前期限时跳过（事件处理不抛错，避免反复重投）。返回是否登记。
     */
    @Transactional
    boolean registerSupplierDelay(String deliveryNo, LocalDate newShipBy, String reason) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        if (!FulfillmentStore.UNSHIPPED.contains(d.status)) {
            return false;
        }
        if (newShipBy == null && SiteContext.chinaSite()) {
            return false; // 供应商没给日期：不自动顺延，由到期提醒交给运营处理（cn-#166）
        }
        LocalDate current = LocalDate.ofInstant(FulfillmentStore.instant(d.currentShipBy), DelayPolicy.BUSINESS_ZONE);
        LocalDate target = newShipBy != null
                ? newShipBy
                : DelayPolicy.newShipBy(
                        null,
                        FulfillmentStore.instant(d.currentShipBy),
                        s.config.getInt("fulfillment.ftc.default-delay-days", 7),
                        s.today());
        if (!target.isAfter(current) || (d.registeredNewShipBy != null && !target.isAfter(d.registeredNewShipBy))) {
            return false;
        }
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("registered_new_ship_by", target)
                        .set("updated_at", s.nowLdt())
                        .eq("delivery_no", d.deliveryNo));
        log.info("supplier delay registered: delivery={} newShipBy={} reason={}", d.deliveryNo, target, reason);
        return true;
    }

    List<DelayNoticeView> list(String orderNo, Long buyerId) {
        List<DelayNoticeView> out = new java.util.ArrayList<>();
        for (DeliveryOrderRow d : s.deliveriesOf(orderNo)) {
            if (buyerId != null && d.buyerId.longValue() != buyerId) {
                continue;
            }
            for (DelayNoticeRow n : notices.selectList(new QueryWrapper<DelayNoticeRow>()
                    .eq("delivery_no", d.deliveryNo)
                    .orderByAsc("seq"))) {
                out.add(view(n, d));
            }
        }
        return out;
    }

    private DelayResponsePolicy.Facts facts(DelayNoticeRow n, DeliveryOrderRow d) {
        return new DelayResponsePolicy.Facts(
                n.response,
                n.seq.equals(d.delaySeq),
                FulfillmentStore.UNSHIPPED.contains(d.status),
                DelayNoticeStatus.CANCELLED.name().equals(d.delayNoticeStatus),
                Boolean.TRUE.equals(n.consentRequired),
                FulfillmentStore.instant(n.consentDeadlineAt),
                s.now());
    }

    DelayNoticeView view(DelayNoticeRow n, DeliveryOrderRow d) {
        DelayResponsePolicy.Facts facts = facts(n, d);
        DelayResponse response = "CONSENT".equals(n.response)
                ? DelayResponse.CONSENT
                : "CANCEL".equals(n.response) ? DelayResponse.CANCEL : null;
        return new DelayNoticeView(
                n.deliveryNo,
                n.seq,
                LocalDate.ofInstant(FulfillmentStore.instant(n.originalShipBy), DelayPolicy.BUSINESS_ZONE),
                n.newShipBy,
                Boolean.TRUE.equals(n.consentRequired),
                FulfillmentStore.instant(n.consentDeadlineAt),
                FulfillmentStore.instant(n.sentAt),
                response,
                FulfillmentStore.instant(n.respondedAt),
                DelayResponsePolicy.consent(n.response),
                DelayResponsePolicy.canConsent(facts),
                DelayResponsePolicy.canCancel(facts),
                DelayResponsePolicy.outcome(facts),
                n.responseSource == null ? null : DelayResponseSource.valueOf(n.responseSource));
    }
}
