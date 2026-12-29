package com.yuanyuan.payment.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 商家收款账户与转账（支付页“商家收款”，iteration-5 #1068）。平台收全款，结算时把应付商家的钱从渠道余额转到商家的渠道账户。
 * 调用方：settlement（转账、撤回）、web-seller（开户）、web-admin（查看）。所有写方法会访问渠道，不能在事务里调用。
 *
 * <p>转账、撤回成功时写资金流水 SELLER_TRANSFER 并发 PayFlowRecorded（refBizType = SELLER_BILL，refBizNo = 结算单号），由结算记账。
 */
public interface SellerPayoutApi {

    /** 本站点能否经渠道给商家转账。 */
    boolean available();

    /** 上次核对时的状态；没开过户为空。平台代交资料的渠道在开通前返回申请的状态，账户号为空（#1072）。 */
    Optional<SellerPayoutAccount> account(long sellerId);

    /** 向渠道核对最新状态；没开过户为空。 */
    Optional<SellerPayoutAccount> refreshAccount(long sellerId);

    /** 没有账户就先建，再返回渠道开户页的一次性链接。渠道没有开户页的用 {@link SellerApplymentApi}。 */
    String startOnboarding(SellerOnboardingRequest request);

    /**
     * 按结算单给商家放款，同一结算单最多成功一次；失败后再调用即重试。先收款后转账的渠道从平台余额转出；合单分账的渠道把
     * 这些订单冻结的货款分账并解冻（iteration-5 #1071）。
     *
     * @param orders 本单里的销售订单与各自应付商家的净额；调账等不属于订单的差额不列，由支付摊到这些订单上
     * @return PENDING 表示还没有结果，稍后用同样的参数再调用
     */
    SellerTransferView transfer(long sellerId, String billNo, Money amount, List<OrderShare> orders, long operatorId);

    /** @param amount 应付商家的净额，可为 0 或负 */
    record OrderShare(String orderNo, Money amount) {}

    /**
     * 从该结算单已转出的款里撤回一部分。合单分账的渠道不支持，买家退款时会自动从商家余额出。
     *
     * @param requestNo 幂等号
     */
    SellerTransferView reverse(String billNo, String requestNo, Money amount, long operatorId);

    /** 某商家最近的转账与撤回。 */
    List<SellerTransferView> transfers(long sellerId, int limit);

    /** @param country ISO 两位国家码 */
    record SellerOnboardingRequest(
            long sellerId, String email, String displayName, String country, String returnUrl, String refreshUrl) {

        @Override
        public String toString() {
            return "SellerOnboardingRequest[sellerId=" + sellerId + "]";
        }
    }

    /**
     * @param status ONBOARDING 资料没交齐 / REVIEWING 渠道审核中 / ACTIVE 可收款 / DISABLED 停用
     * @param requirements 渠道还要补的资料名称
     */
    record SellerPayoutAccount(
            long sellerId,
            String provider,
            String channelAccountId,
            String status,
            List<String> requirements,
            Instant checkedAt) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /**
     * @param kind TRANSFER / REVERSAL
     * @param status PENDING / DONE / FAILED
     * @param channelId 渠道单号
     * @param failCode 渠道拒绝原因；INSUFFICIENT_BALANCE 为余额不足
     */
    record SellerTransferView(
            String transferNo,
            String kind,
            String billNo,
            long sellerId,
            Money amount,
            String status,
            String channelId,
            String failCode,
            Instant createdAt,
            Instant finishedAt) {}
}
