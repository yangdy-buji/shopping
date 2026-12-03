package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;

/** pay_shipping_upload 一行（cn-#36）。packagesJson 只含运单号、平台快递编码、商品描述与已掩码的联系方式。 */
public class ShippingUploadRow {
    public String txnNo;
    public String parentOrderNo;
    public String provider;
    public Long userId;
    public String logisticsType;
    public Boolean allDelivered;
    public String packagesJson;
    public String status;
    public Integer attempts;
    public String lastCode;
    public String lastMessage;
    public LocalDateTime nextRetryAt;
    public LocalDateTime uploadedAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
