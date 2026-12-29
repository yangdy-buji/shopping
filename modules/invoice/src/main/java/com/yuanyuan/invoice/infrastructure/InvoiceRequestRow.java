package com.yuanyuan.invoice.infrastructure;

import java.time.LocalDateTime;

/** invoice_request 一行（cn-#39）。抬头与接收方式是个人信息，日志与事件里不出现。 */
public class InvoiceRequestRow {
    public Long id;
    public String orderNo;
    public String parentOrderNo;
    public Long userId;
    public String bizCode;
    public Boolean special;
    public String titleType;
    public String titleName;
    public String taxNo;
    public String address;
    public String phone;
    public String bankName;
    public String bankAccount;
    public String mobile;
    public String email;
    public Integer titleRev;
    public Integer titleChanges;
    public String status;
    public String currentRecordNo;
    public String failReason;
    /** 由入驻商家开票时的商家编号；为空由平台开具。 */
    public Long sellerId;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;

    public boolean company() {
        return "COMPANY".equals(titleType);
    }
}
