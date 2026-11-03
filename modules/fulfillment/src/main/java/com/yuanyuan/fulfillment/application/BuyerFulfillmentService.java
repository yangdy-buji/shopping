package com.yuanyuan.fulfillment.application;

import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** BuyerFulfillmentApi 实现：物流轨迹（逐包裹）与 FTC 延迟通知回复；只返回本人子单的数据。 */
@Service
class BuyerFulfillmentService implements BuyerFulfillmentApi {

    private final DeliveryQueries queries;
    private final DelayService delays;
    private final VoucherService vouchers;
    private final CredentialService credentials;

    BuyerFulfillmentService(
            DeliveryQueries queries, DelayService delays, VoucherService vouchers, CredentialService credentials) {
        this.queries = queries;
        this.delays = delays;
        this.vouchers = vouchers;
        this.credentials = credentials;
    }

    // ---------------- 迭代 5 切片 5A：服务券与数字凭证 ----------------

    @Override
    @Transactional(readOnly = true)
    public com.yuanyuan.common.PageResult<VoucherView> myVouchers(
            long buyerId, String tab, com.yuanyuan.common.PageQuery page) {
        return vouchers.myVouchers(buyerId, tab, page);
    }

    @Override
    @Transactional(readOnly = true)
    public List<VoucherView> orderVouchers(long buyerId, String orderNo) {
        return vouchers.orderVouchers(buyerId, orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public VoucherDetailView voucherDetail(long buyerId, String voucherNo) {
        return vouchers.detail(buyerId, voucherNo);
    }

    @Override
    @Transactional(readOnly = true)
    public RedeemToken issueRedeemToken(long buyerId, String voucherNo) {
        return vouchers.issueToken(buyerId, voucherNo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CredentialBrief> orderCredentials(long buyerId, String orderNo) {
        return credentials.orderCredentials(buyerId, orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public com.yuanyuan.common.PageResult<CredentialBrief> myCredentials(
            long buyerId, com.yuanyuan.common.PageQuery page) {
        return credentials.myCredentials(buyerId, page);
    }

    @Override
    public CredentialView viewCredential(long buyerId, String deliveryNo, String verificationToken) {
        return credentials.view(buyerId, deliveryNo, verificationToken);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackageTrackingView> getTracking(long buyerId, String orderNo) {
        return queries.tracking(buyerId, orderNo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DelayNoticeView> listDelayNotices(long buyerId, String orderNo) {
        return delays.list(orderNo, buyerId);
    }

    @Override
    public DelayNoticeView respondDelayNotice(RespondDelayCommand cmd) {
        return delays.respond(cmd);
    }
}
