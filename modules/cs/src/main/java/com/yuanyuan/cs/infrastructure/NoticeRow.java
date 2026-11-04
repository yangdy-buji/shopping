package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** report_notice 行（JSON 列以文本存取；反通知方联系方式密文 counter_contact_cipher 不在行对象里，经 JdbcClient 读写）。 */
@TableName("report_notice")
public class NoticeRow {
    @TableId(type = IdType.INPUT)
    public String caseNo;

    public String kind;
    /** JSON 数组 */
    public String offerIds;

    public String description;
    public String workDescription;
    /** JSON 数组 */
    public String infringingUrls;

    public Integer goodFaithStatement;
    public Integer accuracyStatement;
    public String signature;
    public String completeness;
    public String stage;
    public String reviewReason;
    public Long reviewedBy;
    public LocalDateTime reviewedAt;
    public LocalDateTime takenDownAt;
    /** JSON 数组 */
    public String takenDownOfferIds;
    /** JSON 对象：statement、materialLocation、consentToJurisdiction、signature */
    public String counterNotice;

    public LocalDateTime counterReceivedAt;
    public LocalDateTime restoreDueAt;
    public LocalDateTime restoreRemindedAt;
    public Integer rightsHolderAction;
    public String decisionReason;
    public Long decidedBy;
    public LocalDateTime decidedAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
