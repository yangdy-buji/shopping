package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 买家端履约（履约“服务接口（Java）”BuyerFulfillmentApi；调用方 web-buyer，buyerId 由接口层从登录态填入）。
 * 发货单不属于该买家时返回空列表（物流）或 FUL_DELIVERY_NOT_FOUND（延迟回复）。
 *
 * <p>迭代 3：物流轨迹与 FTC 延迟通知回复（respondDelayNotice 见履约“发货时效承诺与延迟”）。服务券、凭证方法（myVouchers、voucherDetail、
 * issueRedeemToken、viewCredential）随虚拟商品加入（变更 iteration-3 #35）。
 */
public interface BuyerFulfillmentApi {

    /** 子单的正向包裹与轨迹（按出库时间）；show_tracking_before_pickup 关闭时揽收前不返回运单号。 */
    List<PackageTrackingView> getTracking(long buyerId, String orderNo);

    /** 子单的延迟通知（含已回复），供订单详情展示“同意等待 / 取消”入口。 */
    List<DelayNoticeView> listDelayNotices(long buyerId, String orderNo);

    /**
     * 回复延迟通知：CONSENT 记 EXPRESS 同意并以 newShipBy 为新期限；CANCEL 记 DECLINED 并发 ShipmentCancelRequired（售后建系统未发货仅退款）。
     * 判定见 DelayNoticeView.respondable / canCancel，不满足时 FUL_DELAY_RESPONSE_CLOSED：同意只能在截止前且未回复时；
     * 取消在最新一次且未发货时都可以（包括同意或视为同意之后）。同一回复重复调用返回原结果。
     */
    DelayNoticeView respondDelayNotice(RespondDelayCommand cmd);

    /**
     * 买家自寄退货可选的快递公司（中国站设计 §5.7 第 4 条，变更 cn-#35）：承运商字典里启用、适用本站（country 为空或等于站点国家）的，
     * 不含 OTHER（买家不填自定义承运商），按 sort_order（第一家为缺省选中：美国站 USPS、中国站顺丰）。中国站各行与快递鸟接入包 carriers() 一致。
     */
    default List<CarrierView> listCarriers() {
        return List.of();
    }

    /** @param trackingRegex 运单号格式（大写后匹配），为空不校验格式 */
    record CarrierView(String carrierCode, String name, String trackingRegex) {}

    record TrackingEventView(Instant eventTime, TrackStatus status, String description, String location) {}

    /** @param estimatedDelivery 承运商预计送达，可空 */
    record PackageTrackingView(
            String packageNo,
            String carrierCode,
            String carrierName,
            String serviceLevel,
            String trackingNo,
            String trackingUrl,
            TrackStatus trackStatus,
            LocalDate estimatedDelivery,
            Instant shippedAt,
            Instant deliveredAt,
            List<Long> itemIds,
            List<TrackingEventView> events) {}

    /**
     * @param consentRequired true = 必须买家明确同意（新日期超过原承诺 30 天或二次延迟），截止前未同意自动取消
     * @param response 买家回复，未回复为空
     * @param respondable 可回复（最新一次、未过截止、未回复）
     * @param canCancel 现在可选择取消退款（同意或视为同意后，发货前仍可取消）
     * @param outcome 这一次通知的结果
     * @param responseSource 回复来源，未回复为空
     */
    record DelayNoticeView(
            String deliveryNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt,
            Instant sentAt,
            DelayResponse response,
            Instant respondedAt,
            DelayConsent consent,
            boolean respondable,
            boolean canCancel,
            DelayNoticeOutcome outcome,
            DelayResponseSource responseSource) {}

    record RespondDelayCommand(long buyerId, String deliveryNo, int seq, DelayResponse response) {}

    // ---------------- 迭代 6 切片 6C：邮件签名链接（免登录，变更 iteration-5 #172） ----------------

    /** 签名链接落地页：通知 + 子单号 + 受影响商品；不含收件人、地址等个人信息。令牌无效或过期抛 FUL_DELAY_LINK_INVALID。 */
    default DelayLinkView delayNoticeByToken(String token) {
        throw new UnsupportedOperationException("delay link not implemented");
    }

    /** 经签名链接回复；判定与登录态回复相同，只有归属从令牌得出。 */
    default DelayLinkView respondDelayNoticeByToken(String token, DelayResponse response) {
        throw new UnsupportedOperationException("delay link not implemented");
    }

    record DelayLinkLine(String title, java.math.BigDecimal quantity) {}

    record DelayLinkView(String orderNo, DelayNoticeView notice, List<DelayLinkLine> lines) {}

    // ---------------- 迭代 5 切片 5A：我的服务券与数字凭证（变更 iteration-5 #1–#29） ----------------

    private static UnsupportedOperationException notYet() {
        return new UnsupportedOperationException("virtual fulfillment not implemented");
    }

    /**
     * 我的服务券（分页，按购买时间倒序）。
     *
     * @param tab ACTIVE（待使用 / 部分使用，含退款中）/ USED（已用完）/ CLOSED（已过期 / 已退款），为空返回全部
     */
    default PageResult<VoucherView> myVouchers(long buyerId, String tab, PageQuery page) {
        throw notYet();
    }

    /** 子单的服务券（订单详情“查看券”）；不属于该买家返回空。 */
    default List<VoucherView> orderVouchers(long buyerId, String orderNo) {
        throw notYet();
    }

    /** 券详情：适用门店与核销记录；不属于该买家抛 FUL_VOUCHER_NOT_FOUND。 */
    default VoucherDetailView voucherDetail(long buyerId, String voucherNo) {
        throw notYet();
    }

    /**
     * 动态核销码：券号 + 过期时间 + 服务端签名的短时令牌（有效 {@code fulfillment.voucher.token-ttl}，默认 90 秒；页面每 60 秒刷新），
     * 不是券号明文，截图转发很快失效。附 8 位备用码（门店无法扫码时手输，须同时核对手机号后 4 位，买家没有手机号时只核对备用码）。
     * 只对可核销的券签发，否则 FUL_VOUCHER_NOT_REDEEMABLE。
     */
    default RedeemToken issueRedeemToken(long buyerId, String voucherNo) {
        throw notYet();
    }

    /** 子单的数字凭证发放记录（不含凭证内容）。 */
    default List<CredentialBrief> orderCredentials(long buyerId, String orderNo) {
        throw notYet();
    }

    /** 我的数字凭证（全部订单，分页）。 */
    default PageResult<CredentialBrief> myCredentials(long buyerId, PageQuery page) {
        throw notYet();
    }

    /**
     * 查看凭证：须带用户模块签发的二次验证令牌（用途 VIEW_CREDENTIAL，10 分钟）；首次查看记 first_viewed_at 并发 CredentialViewed
     * （查看后不再支持无理由退款）。已作废或退款中抛 FUL_CREDENTIAL_VOIDED。每次查看记 view_count。
     */
    default CredentialView viewCredential(long buyerId, String deliveryNo, String verificationToken) {
        throw notYet();
    }

    /**
     * @param status UNUSED / PARTIALLY_USED / USED_UP / REFUNDED / EXPIRED
     * @param refunding 有冻结次数（退款处理中）
     * @param redeemable 当前可出示核销（状态、有效期内、剩余次数 &gt; 0）
     * @param refundPolicy ANYTIME / EXPIRE_AUTO_REFUND / NON_REFUNDABLE
     */
    record VoucherView(
            String voucherNo,
            String orderNo,
            long itemId,
            long offerId,
            String title,
            int totalUses,
            int usedUses,
            int remainingUses,
            int frozenUses,
            int refundedUses,
            int expiredUses,
            String status,
            boolean refunding,
            boolean redeemable,
            Instant validFrom,
            Instant validTo,
            boolean allStores,
            String refundPolicy,
            Instant createdAt) {}

    /** 适用门店（来自商家模块）。 */
    record StoreView(long id, String name, String address, String timezone) {}

    record RedemptionView(
            String redemptionNo,
            String voucherNo,
            long storeId,
            String storeName,
            int uses,
            Instant redeemedAt,
            Instant reversedAt) {}

    record VoucherDetailView(VoucherView voucher, List<StoreView> stores, List<RedemptionView> redemptions) {}

    /**
     * @param token 动态核销码（展示为二维码）
     * @param backupCode 8 位备用码（只给券的持有人）
     * @param refreshAfterSeconds 页面刷新间隔
     */
    record RedeemToken(String voucherNo, String token, Instant expiresAt, String backupCode, int refreshAfterSeconds) {}

    /**
     * @param status SENT / VIEWED / REFUNDING / VOIDED
     * @param viewable 可查看（未作废、不在退款中）
     */
    record CredentialBrief(
            String deliveryNo,
            String orderNo,
            long itemId,
            String title,
            String status,
            boolean viewable,
            Instant sentAt,
            Instant firstViewedAt) {}

    record CredentialView(String deliveryNo, String title, String secret, Instant firstViewedAt, int viewCount) {
        @Override
        public String toString() {
            return "CredentialView[deliveryNo=" + deliveryNo + ", secret=***]";
        }
    }
}
