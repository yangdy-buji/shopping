package com.yuanyuan.payment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("pay_transaction")
public class PayTransactionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String txnNo;
    public String payNo;
    public String provider;
    /** 收款连接（平台 SPI 计划 M5，副本；路由以 channel-payment 的绑定为准）。 */
    public String connectionId;

    public String method;
    public String channelPaymentId;
    public String channelChargeId;
    public String balanceTxnId;
    public String clientSecretEnc;
    /** 前端动作类型（为空即 CLIENT_SECRET；中国站 cn-#29）。 */
    public String frontActionType;
    /** 发起端（cn-#68，web-buyer PaymentClient）：小程序与公众号内付款同为 WECHAT_JSAPI、AppID 不同，按它区分；旧数据为空。 */
    public String clientType;
    /** 已保存的支付方式（切片 P A28）：使用已保存的卡时填 saved_payment_method.id；保存本次的卡时 setup_future_usage = ON_SESSION。 */
    public Long savedMethodId;

    public String setupFutureUsage;
    public String channelCustomerId;
    public Integer attemptNo;
    public String cardFingerprint;
    public String cardBrand;
    public String cardLast4;
    public BigDecimal amount;
    public String currency;
    public String status;
    public BigDecimal refundedAmount;
    public BigDecimal refundingAmount;
    public BigDecimal disputeLostAmount;
    public Boolean refundHold;
    public String failCode;
    public String channelFailCode;
    public String clientIp;
    public String sessionId;
    public String confirmTokenHash;
    public LocalDateTime confirmSubmittedAt;
    public LocalDateTime succeededAt;
    /** 卡校验结果（变更 iteration-5 #805）：所属扣款、AVS、CVC、3DS 与渠道风险；规范化值与原始码，不含卡号与安全码。 */
    public String cardChecksCharge;

    public String avsCheck;
    public String avsLine1Check;
    public String avsPostalCheck;
    public String avsRaw;
    public String cvcCheck;
    public String cvcRaw;
    public String threeDsResult;
    public Boolean threeDsLiabilityShift;
    public String threeDsVersion;
    public String threeDsRaw;
    public String channelRiskLevel;
    public Integer channelRiskScore;
    public LocalDateTime cardChecksAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
