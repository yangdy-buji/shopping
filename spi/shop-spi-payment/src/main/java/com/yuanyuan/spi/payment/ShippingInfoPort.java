package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 发货信息端口（契约 1.2，中国站 cn-#36）：微信小程序「发货信息管理服务」要求小程序内微信支付的实物订单发货后上传快递公司与运单号，
 * 否则资金结算受影响。不经熔断：失败由平台按退避重试并在后台列出。渠道的业务结果（已上传、需重试、拒绝）放在返回值里，不抛异常。
 */
public interface ShippingInfoPort {

    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    ShippingInfoResult upload(CallContext ctx, ShippingInfoRequest request);
}
