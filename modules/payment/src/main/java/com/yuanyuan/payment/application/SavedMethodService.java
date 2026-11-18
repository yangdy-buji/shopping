package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.PaymentApi.SavedMethodView;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.SavedMethodApi;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.CustomerRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.SavedRow;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 已保存的支付方式（{@link SavedMethodApi}，切片 P A28，变更 iteration-4 #366）与收银台所需的保存 / 使用参数（{@link #setupFor}）。
 * 渠道调用（建 Customer、解除关联）一律在事务外。
 */
@Service
class SavedMethodService implements SavedMethodApi {

    private static final Logger log = LoggerFactory.getLogger(SavedMethodService.class);
    static final String BUYER = "BUYER";
    static final String ON_SESSION = "ON_SESSION";

    private final PaySupport s;
    private final SavedMethodMapper rows;
    private final PayOrderMapper orders;
    private final ChannelPaymentApi channels;
    private final PayTokens tokens;

    SavedMethodService(
            PaySupport s, SavedMethodMapper rows, PayOrderMapper orders, ChannelPaymentApi channels, PayTokens tokens) {
        this.s = s;
        this.rows = rows;
        this.orders = orders;
        this.channels = channels;
        this.tokens = tokens;
    }

    /**
     * 本次支付的保存 / 使用参数。
     *
     * @param savedMethodId 使用已保存的卡（为空 = 新卡）
     * @param channelPaymentMethodId 已保存卡的渠道 PaymentMethod ID
     * @param setupFutureUsage ON_SESSION = 保存本次的卡
     * @param identity 已保存卡的支付方式身份哈希（prepare 时代替 inspect）
     */
    record Setup(
            Long savedMethodId,
            String channelCustomerId,
            String channelPaymentMethodId,
            String setupFutureUsage,
            String identity,
            String brand,
            String last4,
            String method) {

        static final Setup NONE = new Setup(null, null, null, null, null, null, null, null);
    }

    /** 收银台：校验已保存卡归属、确保渠道 Customer（建在事务外）。新卡且不保存时返回 {@link Setup#NONE}。 */
    Setup setupFor(String provider, long userId, Long savedMethodId, boolean save) {
        if (savedMethodId != null) {
            SavedRow r = owned(userId, savedMethodId);
            if (expired(r)) {
                throw new BizException(PaymentError.PAY_METHOD_NOT_FOUND);
            }
            return new Setup(r.id, r.channelCustomerId, r.channelPmId, null, r.fingerprint, r.brand, r.last4, r.method);
        }
        if (!save) {
            return Setup.NONE;
        }
        return new Setup(null, ensureCustomer(provider, userId), null, ON_SESSION, null, null, null, null);
    }

    /** 付款方的渠道 Customer：没有则在渠道新建（Idempotency-Key = cus:BUYER:{userId}）后登记。 */
    String ensureCustomer(String provider, long userId) {
        CustomerRow c = rows.findCustomer(BUYER, userId, provider);
        if (c != null) {
            return c.channelCustomerId;
        }
        String id;
        try {
            id = channels.ensureCustomer(provider, BUYER + ":" + userId);
        } catch (BizException e) {
            throw CheckoutPaymentService.channelError(e);
        }
        CustomerRow n = new CustomerRow();
        n.id = s.ids.nextId();
        n.payerType = BUYER;
        n.userId = userId;
        n.provider = provider;
        n.connectionId = channels.connectionOf(provider, "CUSTOMER", id); // Customer 属于具体收款连接（平台 SPI 计划 M5-7）
        n.channelCustomerId = id;
        n.createdAt = s.nowUtc();
        s.tx(st -> rows.insertCustomerIgnore(n));
        return rows.findCustomer(BUYER, userId, provider).channelCustomerId;
    }

    /**
     * 收款成功后保存本次的卡（{@link PostPaymentService}）：同一买家同一张卡（支付方式身份相同）只保留最新的一条，旧的置 DETACHED 并在渠道解除关联。
     * 渠道没返回支付方式（如 stripe-mock 样例不含 card）时不保存。
     */
    void saveFromPayment(PayTransactionRow t, ChannelPaymentQueryResult q) {
        PaymentMethodPreview pm = q.paymentMethod();
        if (pm == null || pm.channelPaymentMethodId() == null) {
            log.warn("pay txn {} asked to save the card but the channel returned no payment method", t.txnNo);
            return;
        }
        PayOrderRow o = orders.findByPayNo(t.payNo);
        if (o == null || !BUYER.equals(o.payerType) || o.userId == null || o.userId <= 0) {
            return;
        }
        String customer = q.channelCustomerId() != null ? q.channelCustomerId() : t.channelCustomerId;
        if (customer == null) {
            return;
        }
        String identity = pm.fingerprint() == null ? t.cardFingerprint : tokens.identity(pm.fingerprint());
        long userId = o.userId;
        List<SavedRow> replaced = s.tx(st -> {
            if (rows.findByChannelPm(t.provider, pm.channelPaymentMethodId()) != null) {
                return List.<SavedRow>of();
            }
            List<SavedRow> active = rows.active(BUYER, userId);
            List<SavedRow> same = active.stream()
                    .filter(r -> identity != null && identity.equals(r.fingerprint))
                    .toList();
            boolean wasDefault = active.isEmpty() || same.stream().anyMatch(r -> Boolean.TRUE.equals(r.isDefault));
            same.forEach(r -> rows.detach(r.id, s.nowUtc()));
            SavedRow n = new SavedRow();
            n.id = s.ids.nextId();
            n.payerType = BUYER;
            n.userId = userId;
            n.provider = t.provider;
            n.connectionId = t.connectionId; // 已保存的卡属于本次收款的连接（M5-7）
            n.channelCustomerId = customer;
            n.channelPmId = pm.channelPaymentMethodId();
            n.method = PaymentMappings.fromChannel(pm.method()).name();
            n.brand = clip(pm.brand(), 16);
            n.last4 = pm.last4() != null && pm.last4().length() > 4
                    ? pm.last4().substring(pm.last4().length() - 4)
                    : pm.last4();
            n.expMonth = pm.expMonth();
            n.expYear = pm.expYear();
            n.fingerprint = identity;
            n.usageScope = t.setupFutureUsage;
            n.isDefault = wasDefault;
            n.sourceTxnNo = t.txnNo;
            n.createdAt = s.nowUtc();
            rows.insertIgnore(n);
            if (wasDefault) {
                rows.clearDefault(BUYER, userId, n.id, s.nowUtc());
            }
            return same;
        });
        for (SavedRow r : replaced) {
            detachQuietly(r);
        }
        log.info("saved payment method from txn {} (replaced {})", t.txnNo, replaced.size());
    }

    // ---------------------------------------------------------------- SavedMethodApi

    @Override
    public List<SavedMethodView> listSavedMethods(long userId) {
        return rows.active(BUYER, userId).stream()
                .filter(r -> !expired(r))
                .map(SavedMethodService::view)
                .toList();
    }

    @Override
    public void setDefault(long userId, long savedMethodId) {
        s.tx(st -> {
            SavedRow r = owned(userId, savedMethodId);
            rows.markDefault(r.id, s.nowUtc());
            rows.clearDefault(BUYER, userId, r.id, s.nowUtc());
            return null;
        });
    }

    @Override
    public void deleteSavedMethod(long userId, long savedMethodId) {
        SavedRow r = rows.find(savedMethodId);
        if (r == null || !BUYER.equals(r.payerType) || r.userId == null || r.userId != userId) {
            throw new BizException(PaymentError.PAY_METHOD_NOT_FOUND);
        }
        if (!"ACTIVE".equals(r.status)) {
            return;
        }
        if (r.subscriptionInUse != null && r.subscriptionInUse > 0) {
            throw new BizException(PaymentError.PAY_METHOD_IN_USE);
        }
        try {
            channels.detachPaymentMethod(r.provider, r.channelPmId);
        } catch (BizException e) {
            throw new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
        }
        s.tx(st -> rows.detach(r.id, s.nowUtc()));
        log.info("saved payment method {} deleted by buyer", r.id);
    }

    // ---------------------------------------------------------------- 工具

    private SavedRow owned(long userId, long savedMethodId) {
        SavedRow r = rows.find(savedMethodId);
        if (r == null
                || !BUYER.equals(r.payerType)
                || r.userId == null
                || r.userId != userId
                || !"ACTIVE".equals(r.status)) {
            throw new BizException(PaymentError.PAY_METHOD_NOT_FOUND);
        }
        return r;
    }

    private void detachQuietly(SavedRow r) {
        try {
            channels.detachPaymentMethod(r.provider, r.channelPmId);
        } catch (RuntimeException e) {
            log.warn("detach replaced payment method {} failed: {}", r.id, e.toString());
        }
    }

    /** 有效期到当月月底（卡的惯例）。 */
    boolean expired(SavedRow r) {
        if (r.expYear == null || r.expMonth == null) {
            return false;
        }
        LocalDate today = LocalDate.ofInstant(s.now(), ZoneOffset.UTC);
        return r.expYear < today.getYear() || r.expYear == today.getYear() && r.expMonth < today.getMonthValue();
    }

    static SavedMethodView view(SavedRow r) {
        PaymentMethodType m;
        try {
            m = PaymentMethodType.valueOf(r.method);
        } catch (RuntimeException e) {
            m = PaymentMethodType.CARD;
        }
        return new SavedMethodView(
                r.id,
                m,
                r.brand,
                r.last4,
                r.expMonth,
                r.expYear,
                Boolean.TRUE.equals(r.isDefault),
                r.subscriptionInUse != null && r.subscriptionInUse > 0);
    }

    private static String clip(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
