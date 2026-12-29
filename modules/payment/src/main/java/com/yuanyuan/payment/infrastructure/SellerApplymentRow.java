package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;

/** pay_seller_applyment（iteration-5 #1072）。 */
public class SellerApplymentRow {
    public Long sellerId;
    public String applymentNo;
    public String provider;
    public String status;
    public String accountTail;
    public String actionUrl;
    public String notes;
    public Long submittedBy;
    public LocalDateTime submittedAt;
    public LocalDateTime checkedAt;
    public Integer version;
}
