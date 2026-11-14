package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 product_submission（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product_submission")
public class ProductSubmissionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String submissionType;
    public Long targetProductId;
    public String payload;
    public String evidence;
    public Long listingTaskId;
    public String listingSubmissionNo;
    public String status;
    /** 后台员工提交时的员工账号；发品协议等为空（变更 iteration-5 #778）。 */
    public Long submittedBy;

    public Long reviewerId;
    public String reviewNote;
    public Long resultProductId;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
