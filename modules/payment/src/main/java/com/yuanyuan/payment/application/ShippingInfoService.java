package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PaySplitMapper;
import com.yuanyuan.payment.infrastructure.PaySplitMapper.PaySplitRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ShippingUploadMapper;
import com.yuanyuan.payment.infrastructure.ShippingUploadRow;
import com.yuanyuan.user.api.WechatAuthApi;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 小程序发货信息上传（中国站 C3-3d，变更 cn-#36）。
 *
 * <ul>
 *   <li>登记：父单已支付、成功的尝试是微信支付且前端动作为 WECHAT_JSAPI（小程序内付款）才登记；网页扫码（Native）、公众号内付款
 *       （手机微信内置浏览器的 JSAPI，发起端 wechat-h5，cn-#68）与其他支付方式不登记
 *   <li>上传在登记事务提交后进行（渠道调用不放在数据库事务里），失败按 {@link #BACKOFF} 退避由定时任务重试，用完或渠道拒绝记 FAILED，后台列出与重试
 *   <li>openid 发送时按付款用户经用户模块现查（与收款同一 AppID），不落库；upload_time 每次发送现取，满足“晚于上次上传”的要求
 * </ul>
 */
@Service
public class ShippingInfoService implements PaymentShippingApi {

    private static final Logger log = LoggerFactory.getLogger(ShippingInfoService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Set<String> PROVIDERS = Set.of("wechatpay", "wechatpay-ecommerce");
    /** 微信每笔（子）订单最多收 15 个包裹。 */
    static final int MAX_PACKAGES = 15;
    /** 第 n 次失败后的等待（共 7 次重试，合计约 45 小时）；用完记 FAILED。 */
    static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofMinutes(30),
            Duration.ofHours(2),
            Duration.ofHours(6),
            Duration.ofHours(12),
            Duration.ofHours(24));
    /** 发送租约：占住后这段时间内其他路径不会再发（微信上传超时最长 10 秒）。 */
    static final Duration LEASE = Duration.ofMinutes(5);

    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final ShippingUploadMapper uploads;
    private final ChannelPaymentApi channels;
    private final WechatAuthApi wechat;
    private final PaySupport s;
    private final PaySplitMapper splits;

    ShippingInfoService(
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ShippingUploadMapper uploads,
            ChannelPaymentApi channels,
            WechatAuthApi wechat,
            PaySupport s,
            PaySplitMapper splits) {
        this.orders = orders;
        this.txns = txns;
        this.uploads = uploads;
        this.channels = channels;
        this.wechat = wechat;
        this.s = s;
        this.splits = splits;
    }

    /**
     * 独立事务（REQUIRES_NEW）：交易监听器在自己的事务里调用，这里出错不会把监听器事务标成只能回滚；监听器事务之后失败而事件重投时，
     * 已登记的行让本方法返回 ALREADY_REQUESTED。
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public RequestOutcome requestShippingUpload(ShippingUploadRequest request) {
        PayOrderRow o = orders.findByParent(request.parentOrderNo());
        if (o == null || o.paidTxnNo == null) {
            return RequestOutcome.NOT_APPLICABLE;
        }
        PayTransactionRow t = txns.findByTxnNo(o.paidTxnNo);
        if (t == null
                || !"SUCCEEDED".equals(t.status)
                || !PROVIDERS.contains(t.provider)
                || !"WECHAT_JSAPI".equals(t.frontActionType)
                || CheckoutPaymentService.officialAccount(t.clientType)) {
            return RequestOutcome.NOT_APPLICABLE;
        }
        LocalDateTime now = s.nowUtc();
        ShippingUploadRow r = new ShippingUploadRow();
        r.txnNo = t.txnNo;
        r.parentOrderNo = request.parentOrderNo();
        r.provider = t.provider;
        r.userId = o.userId;
        r.logisticsType = request.logisticsType();
        r.allDelivered = true;
        r.packagesJson = JSON.writeValueAsString(request.packages());
        r.status = "PENDING";
        r.nextRetryAt = now;
        r.createdAt = now;
        r.updatedAt = now;
        if (uploads.insertIgnore(r) == 0) {
            return RequestOutcome.ALREADY_REQUESTED;
        }
        String txnNo = t.txnNo;
        s.afterCommit("shipping-info-upload", () -> upload(txnNo));
        return RequestOutcome.REQUESTED;
    }

    @Override
    public List<ShippingUploadView> listShippingUploads(String status, int limit) {
        String st = status == null || status.isBlank() ? null : status.trim();
        return uploads.list(st, Math.clamp(limit, 1, 200)).stream()
                .map(ShippingInfoService::view)
                .toList();
    }

    @Override
    @Transactional
    public ShippingUploadView retryShippingUpload(String txnNo, long operatorId) {
        ShippingUploadRow r = uploads.find(txnNo);
        if (r == null) {
            throw new BizException(PaymentError.PAY_SHIPPING_UPLOAD_NOT_FOUND);
        }
        if (uploads.requeue(txnNo, s.nowUtc()) == 0) {
            throw new BizException(PaymentError.PAY_SHIPPING_UPLOAD_NOT_RETRYABLE);
        }
        log.info("shipping info upload requeued: txn={}, operator={}", txnNo, operatorId);
        s.afterCommit("shipping-info-upload", () -> upload(txnNo));
        return view(uploads.find(txnNo));
    }

    /** 定时任务：到期的 PENDING 行逐个上传。 */
    public void uploadDue() {
        for (ShippingUploadRow r : uploads.due(s.nowUtc(), 50)) {
            send(r);
        }
    }

    void upload(String txnNo) {
        ShippingUploadRow r = uploads.find(txnNo);
        if (r != null && "PENDING".equals(r.status)) {
            send(r);
        }
    }

    private void send(ShippingUploadRow r) {
        // 先占住再发：提交后上传、定时任务、后台重试可能同时选中同一行，重复发送会用掉微信给每笔支付的唯一一次修改机会
        LocalDateTime claimedAt = s.nowUtc();
        if (uploads.claim(r.txnNo, r.version, claimedAt.plus(LEASE), claimedAt) == 0) {
            return;
        }
        int version = r.version + 1;
        ChannelPaymentApi.ShippingUploadResult res = call(r);
        LocalDateTime now = s.nowUtc();
        int attempt = r.attempts + 1;
        String status;
        LocalDateTime next = null;
        LocalDateTime uploadedAt = null;
        if (res.done()) {
            status = "UPLOADED";
            uploadedAt = now;
        } else if (res.retryable() && attempt <= BACKOFF.size()) {
            status = "PENDING";
            next = now.plus(BACKOFF.get(attempt - 1));
        } else {
            status = "FAILED";
        }
        String message = res.message() == null
                ? null
                : res.message().substring(0, Math.min(255, res.message().length()));
        if (uploads.recordAttempt(r.txnNo, version, status, res.code(), message, next, uploadedAt, now) == 0) {
            log.info("shipping info upload changed concurrently: txn={}", r.txnNo);
            return;
        }
        if ("FAILED".equals(status)) {
            log.warn("shipping info upload failed: txn={}, parent={}, code={}", r.txnNo, r.parentOrderNo, res.code());
        }
    }

    private ChannelPaymentApi.ShippingUploadResult call(ShippingUploadRow r) {
        try {
            PayTransactionRow t = txns.findByTxnNo(r.txnNo);
            String appId = channels.clientConfig(r.provider).getOrDefault("appId", "");
            String openid =
                    appId.isBlank() ? null : wechat.openidOf(r.userId, appId).orElse(null);
            if (openid == null) {
                return new ChannelPaymentApi.ShippingUploadResult(
                        "REJECTED", "PAYER_MISSING", "payer openid not found");
            }
            List<ShippingPackage> packages =
                    JSON.readValue(r.packagesJson, new TypeReference<List<ShippingPackage>>() {});
            return channels.uploadShippingInfo(new ChannelPaymentApi.ShippingUploadCommand(
                    r.provider,
                    t.channelPaymentId == null ? r.txnNo : t.channelPaymentId,
                    openid,
                    r.logisticsType,
                    Boolean.TRUE.equals(r.allDelivered),
                    bySplit(packages, splits.ofTxn(r.txnNo)),
                    s.now()));
        } catch (RuntimeException e) {
            log.warn(
                    "shipping info upload error: txn={}, {}",
                    r.txnNo,
                    e.getClass().getSimpleName());
            return new ChannelPaymentApi.ShippingUploadResult(
                    "RETRY", "ERROR", e.getClass().getSimpleName());
        }
    }

    /** 合单支付：包裹归到各自的子单；说明整个父单的（虚拟、自提）每个子单各带一份。不是合单支付时原样带上。 */
    static List<ChannelPaymentApi.ShippingPackageDto> bySplit(
            List<ShippingPackage> packages, List<PaySplitRow> splits) {
        if (splits.isEmpty()) {
            return packages.stream().map(p -> dto(p, "")).toList();
        }
        List<ChannelPaymentApi.ShippingPackageDto> out = new ArrayList<>();
        for (PaySplitRow x : splits) {
            packages.stream()
                    .filter(p -> p.orderNo() == null
                            || p.orderNo().isEmpty()
                            || p.orderNo().equals(x.orderNo))
                    .limit(MAX_PACKAGES)
                    .forEach(p -> out.add(dto(p, x.splitNo)));
        }
        return out;
    }

    private static ChannelPaymentApi.ShippingPackageDto dto(ShippingPackage p, String splitNo) {
        return new ChannelPaymentApi.ShippingPackageDto(
                p.trackingNo(), p.carrierCode(), p.itemDesc(), p.receiverContact(), splitNo);
    }

    private static ShippingUploadView view(ShippingUploadRow r) {
        int count;
        try {
            count = JSON.readTree(r.packagesJson).size();
        } catch (RuntimeException e) {
            count = 0;
        }
        return new ShippingUploadView(
                r.txnNo,
                r.parentOrderNo,
                r.provider,
                r.logisticsType,
                count,
                r.status,
                r.attempts == null ? 0 : r.attempts,
                r.lastCode,
                r.lastMessage,
                instant(r.nextRetryAt),
                instant(r.uploadedAt),
                instant(r.createdAt));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
