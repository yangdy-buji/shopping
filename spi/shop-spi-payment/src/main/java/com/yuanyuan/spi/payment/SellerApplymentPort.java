package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 商家进件端口（契约 1.5，#1070）：渠道没有自己的开户页、要平台代商家提交资料时用（微信支付平台收付通）。
 * 证件与银行账户属于敏感信息：只在提交时经过，不进日志，异常消息里也不能带。
 */
public interface SellerApplymentPort {

    /** 上传一张证件图片，返回渠道的图片标识。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    String uploadImage(CallContext ctx, String fileName, byte[] content);

    /** 提交申请；同一申请号被驳回后可以改了再交。 */
    @SpiOperation(timeoutMs = PaymentTimeouts.WRITE_MS)
    ApplymentStatus submit(CallContext ctx, ApplymentRequest request);

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    ApplymentStatus query(CallContext ctx, String applymentNo);
}
