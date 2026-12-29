package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;
import java.util.Map;
import java.util.Optional;

/**
 * 支付提供方（Stripe、PayPal……）。胖接口按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：没有的端口返回 {@link Optional#empty()}，
 * 声明的 {@link PaymentCapability} 必须与提供的端口一致（TCK 校验）。
 *
 * <p>所有方法以 {@link CallContext} 为首参：连接、凭证、令牌缓存、合并后的参数都从这里取，包不自己读配置与环境变量。
 * {@link #health} 只看本连接的凭证与参数是否齐全，不访问外部系统（平台据此判断「渠道已就绪」）。
 */
@SpiContract(capability = "payment", version = "1.5")
public interface PaymentProvider extends CapabilityProvider {

    /** webhook 验签与解析（必备）。 */
    WebhookPort webhooks();

    /** 前端组件的公开参数（不含密钥），如 PayPal 的 clientId 与 environment；没有时为空表。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    Map<String, String> clientConfig(CallContext ctx);

    /** 收款：建单、预览支付方式、确认、查询、取消。 */
    Optional<PaymentsPort> payments();

    /** 退款。 */
    Optional<RefundsPort> refunds();

    /** 拒付查询、提交证据、接受拒付。 */
    Optional<DisputesPort> disputes();

    /** 对账：日结算明细、事件补拉。 */
    Optional<ReconciliationPort> reconciliation();

    /** 钱包：钱包类订单（PayPal）与已保存的支付工具（Customer、解除绑定）。 */
    Optional<WalletPort> wallet();

    /** 发货信息上传（契约 1.2，中国站 cn-#36：微信小程序发货信息管理）；缺省没有。 */
    default Optional<ShippingInfoPort> shippingInfo() {
        return Optional.empty();
    }

    /** 商家收款账户与转账（契约 1.4，iteration-5 #1068：美国站平台入驻）；缺省没有。 */
    default Optional<SellerPayoutPort> sellerPayouts() {
        return Optional.empty();
    }

    /** 合单支付的分账（契约 1.5，iteration-5 #1070：中国站平台入驻）；有这个端口的提供方建单必须带子单；缺省没有。 */
    default Optional<SplitSettlementPort> splitSettlement() {
        return Optional.empty();
    }

    /** 商家进件（契约 1.5，#1070）；缺省没有。 */
    default Optional<SellerApplymentPort> sellerApplyments() {
        return Optional.empty();
    }
}
