package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules.LabelFailure;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.CreateReturnLabelCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLabelView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLineDto;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 退货预付面单：抢占、事务外购买、回写，失败登记重试或转客服（从 {@link ReturnFlow} 拆出，iteration-5 #888）。 */
@Component
class ReturnLabels {

    private static final Logger log = LoggerFactory.getLogger(ReturnLabels.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final FulfillmentApi fulfillment;
    private final AftersaleCloser closer;
    private final RedeliveryAddresses addresses;

    ReturnLabels(
            AftersaleSupport s,
            AftersaleStore store,
            FulfillmentApi fulfillment,
            AftersaleCloser closer,
            RedeliveryAddresses addresses) {
        this.s = s;
        this.store = store;
        this.fulfillment = fulfillment;
        this.closer = closer;
        this.addresses = addresses;
    }

    /** 本次要买的面单：在第一段短事务内读出，事务外调用履约。 */
    private record LabelRequest(ReturnShipmentRow current, CreateReturnLabelCommand command) {}

    /**
     * 生成预付面单（幂等：已有面单直接返回）；面单费按责任计入从退款扣除的面单费或卖家承担运费。
     *
     * <p>三段（review 跟进 C，变更 iteration-4 #193）：外部面单购买（EasyPost）不在售后单行锁内——
     * ① 短事务锁行、校验、抢占购买占位并组装请求；② 挂起事务后调履约 createReturnLabel（履约按“售后单号#1”幂等：已写包裹直接返回，
     * 渠道层按同一键登记、重试先查上次是否已买到）；
     * ③ 短事务重新锁行回写并释放占位。②期间售后单被关闭或改为买家自寄时，关闭 / 自寄看不到面单而不会作废它，所以③发现不再需要时自行作废。
     *
     * <p>购买占位（变更 iteration-4 #240，原 #198 剩余风险）：return_shipment 每个售后单唯一一行，①用条件更新写入令牌与租约
     * （{@link #LABEL_CLAIM_LEASE_KEY}，默认 5 分钟，远大于履约询价 + 购买的超时），只有抢到的请求进入②；并发的请求直接返回当前行
     * （还没有面单，买家页显示生成中）。②失败释放占位允许重试；进程在②中退出时占位留到租约过期，之后的请求接管，
     * 履约 / 渠道按同一幂等键先查上次是否已买到，不会重复扣费。仍存的极端情况：租约过期时原请求仍在调渠道（超时远小于租约，视为可接受）。
     */
    ReturnShipmentRow ensureLabel(String no) {
        String token = s.no("LC");
        LabelRequest req = s.txNew(st -> claimLabel(store.lock(no), token));
        if (req.command() == null) {
            return req.current();
        }
        long shipmentId = req.current().id;
        ReturnLabelView v;
        try {
            v = s.outsideTx(st -> fulfillment.createReturnLabel(req.command()));
        } catch (RuntimeException e) {
            releaseClaim(no, shipmentId, token);
            recordLabelFailure(no, e);
            throw e;
        }
        return s.txNew(st -> {
            ReturnShipmentRow r = writeLabel(store.lock(no), v);
            store.misc.releaseLabelClaim(shipmentId, token);
            store.misc.clearLabelFailure(shipmentId);
            if (r != null) {
                r.labelClaimToken = null;
                r.labelClaimUntil = null;
            }
            return r;
        });
    }

    static final String LABEL_CLAIM_LEASE_KEY = "aftersale.label-claim-lease";

    static final Duration DEFAULT_LABEL_CLAIM_LEASE = Duration.ofMinutes(5);

    /** ①：需要买面单时抢占占位；没抢到（另一请求正在购买）返回空命令。 */
    private LabelRequest claimLabel(Agg a, String token) {
        LabelRequest req = labelRequest(a);
        if (req.command() == null) {
            return req;
        }
        ReturnShipmentRow r = req.current();
        LocalDateTime now = s.nowUtc();
        Duration lease = s.config.getDuration(LABEL_CLAIM_LEASE_KEY, DEFAULT_LABEL_CLAIM_LEASE);
        if (store.misc.claimLabel(r.id, token, now.plus(lease), now) == 0) {
            return new LabelRequest(r, null);
        }
        if (r.labelClaimToken != null) {
            // 上一个占位租约已过期（进程在购买中退出）：接管，履约 / 渠道按幂等键先查是否已买到
            log.warn("aftersale {} return label claim expired, taking over", a.no());
        }
        r.labelClaimToken = token;
        r.labelClaimUntil = now.plus(lease);
        return req;
    }

    static final String LABEL_FAILED_CASE = "RETURN_LABEL_FAILED";

    /**
     * 面单购买失败（E28，变更 iteration-5 #711）：可重试的（承运商临时错误、渠道不可用、超时）按 5 / 15 分钟退避登记下次重试，
     * 由 aftersale.compensate 扫描 label_retry_at 重买（履约按“售后单号#1”幂等）；不可重试（承运商拒收、地址无效等）或第 3 次仍失败时
     * 标记最终失败（条件更新只成功一次）→ 记买家可见日志“可改为自寄” → 转客服 RETURN_LABEL_FAILED。独立短事务，失败只记日志。
     */
    void recordLabelFailure(String no, RuntimeException e) {
        boolean biz = e instanceof BizException;
        Object detail = biz ? ((BizException) e).details().get("reason") : null;
        String reason = ReturnFollowUpRules.labelFailReason(biz, detail == null ? null : detail.toString());
        LabelFailReason parsed = LabelFailReason.parse(reason);
        boolean retryable = ReturnFollowUpRules.PROVIDER_ERROR.equals(reason) || (parsed != null && parsed.retryable());
        try {
            s.txNew(st -> {
                Agg a = store.lock(no);
                ReturnShipmentRow r = a.shipment;
                if (r == null || labelRequest(a).command() == null) {
                    return null; // 已有面单、已改自寄 / 关闭，或已最终失败
                }
                int count = (r.labelFailCount == null ? 0 : r.labelFailCount) + 1;
                LabelFailure f = ReturnFollowUpRules.afterLabelFailure(count, retryable, s.now());
                LocalDateTime now = s.nowUtc();
                store.misc.recordLabelFailure(
                        r.id, reason, f.retryAt() == null ? null : AftersaleSupport.utc(f.retryAt()), now);
                log.warn(
                        "aftersale {} return label failed ({}), attempt {}, retry at {}",
                        no,
                        reason,
                        count,
                        f.retryAt());
                if (f.giveUp() && store.misc.markLabelFailed(r.id, now) == 1) {
                    store.log(
                            no,
                            Actor.SYSTEM,
                            AftersaleAction.RETURN_LABEL_FAILED,
                            null,
                            null,
                            "We couldn't create a prepaid return label. You can ship the item yourself and add the"
                                    + " tracking number. Our support team has been notified.",
                            null,
                            true);
                    closer.openCase(a, LABEL_FAILED_CASE, ReturnFollowUpRules.labelFailedSubject(reason), Priority.P2);
                }
                return null;
            });
        } catch (RuntimeException x) {
            log.error("aftersale {} record return label failure failed: {}", no, x.toString());
        }
    }

    /** 补偿任务：到期的面单重试（E28）。返回重试成功的单数。 */
    int retryDueLabels(int limit) {
        int n = 0;
        for (String no : store.misc.dueLabelRetries(s.nowUtc(), limit)) {
            com.yuanyuan.common.job.JobRound.item();
            try {
                ReturnShipmentRow r = ensureLabel(no);
                if (r != null && r.labelUrl != null) {
                    n++;
                } else if (r != null && r.id != null) {
                    // 没有买（已改自寄 / 关闭 / 另一请求正在买）：清掉重试时间，另一请求失败时会重新登记
                    store.misc.clearLabelRetry(r.id);
                }
            } catch (RuntimeException e) {
                // 失败已在 ensureLabel 内登记下次重试或转客服
                log.info("aftersale {} return label retry failed: {}", no, e.toString());
            }
        }
        return n;
    }

    private void releaseClaim(String no, long shipmentId, String token) {
        try {
            s.txNew(st -> store.misc.releaseLabelClaim(shipmentId, token));
        } catch (RuntimeException e) {
            // 释放失败只是要等租约过期才能重试，不掩盖购买失败本身
            log.error("aftersale {} release return label claim failed: {}", no, e.toString());
        }
    }

    /** ③：回写面单与面单费；并发的另一次已回写时原样返回，购买期间不再需要时作废刚买的面单。 */
    private ReturnShipmentRow writeLabel(Agg a, ReturnLabelView v) {
        String no = a.no();
        ReturnShipmentRow r = a.shipment;
        if (r == null || r.labelUrl != null) {
            return r; // 另一次（占位被接管后）已回写
        }
        if (labelRequest(a).command() == null) {
            // 购买期间状态已变（关闭 / 自寄 / 已作废）：作废刚买的面单（履约登记，提交后调渠道）
            fulfillment.voidReturnLabel(no);
            if (!Boolean.TRUE.equals(r.labelVoided)) {
                r.labelVoided = true;
                r.updatedAt = s.nowUtc();
                store.misc.updateShipment(r);
                r.version++;
            }
            return r;
        }
        boolean charge = Boolean.TRUE.equals(r.chargeBuyer);
        r.packageNo = v.packageNo();
        r.carrierCode = v.carrierCode();
        r.trackingNo = v.trackingNo();
        r.labelUrl = v.labelUrl();
        r.qrCodeUrl = v.qrCodeUrl();
        r.labelFee = v.fee() == null ? BigDecimal.ZERO : v.fee().amount();
        r.labelExpiresAt = AftersaleSupport.utc(v.expiresAt());
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        if (charge) {
            a.o.returnLabelFee = r.labelFee;
        } else {
            a.o.sellerBorneFreight = AftersaleSupport.moneyOrZero(a.o.sellerBorneFreight)
                    .plus(Money.of(r.labelFee, SiteContext.currency()))
                    .amount();
        }
        store.save(a.o);
        return r;
    }

    /** 买家另填过取件地址（自提订单的收货地址是门店，没填就不能上门取件）。 */
    boolean collectable(String aftersaleNo) {
        return addresses.load(aftersaleNo) != null;
    }

    /** 是否需要买面单：已有、已作废、不在待买家退货或不是预付面单 / 二维码方式时 command 为空。 */
    private LabelRequest labelRequest(Agg a) {
        ReturnShipmentRow r = a.shipment;
        if (r == null || r.labelUrl != null || Boolean.TRUE.equals(r.labelVoided) || r.labelFailedAt != null) {
            // 已最终失败（变更 iteration-5 #711）：不再自动购买，客服处理或买家改自寄
            return new LabelRequest(r, null);
        }
        ReturnMethod m = ReturnMethod.valueOf(r.method);
        boolean waiting = a.status() == AftersaleStatus.WAIT_BUYER_RETURN;
        if (!waiting || (m != ReturnMethod.PREPAID_LABEL && m != ReturnMethod.QR_CODE)) {
            return new LabelRequest(r, null);
        }
        List<ReturnLineDto> lines = a.items.stream()
                .filter(i -> i.quantity.signum() > 0)
                .map(i -> new ReturnLineDto(i.itemId, new Quantity(i.quantity)))
                .toList();
        return new LabelRequest(
                r,
                new CreateReturnLabelCommand(
                        a.no(),
                        a.o.orderNo,
                        a.o.returnWarehouseId,
                        lines,
                        Boolean.TRUE.equals(r.chargeBuyer),
                        addresses.load(a.no())));
    }
}
