package com.yuanyuan.product.infrastructure.listing;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("listing_submission")
public class ListingSubmissionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String submissionNo;
    public Long sellerId;
    public String externalRef;
    public Integer revision;
    public String specVersion;
    public String categorySpecEtag;
    public Long categoryId;
    public String contentKey;
    public String content;
    public String contentSha256;
    public Boolean publishIntent;
    public String status;
    /** JSON 数组。 */
    public String issues;

    public Integer errorCount;
    public Integer warningCount;
    public Long productSubmissionId;
    public String clientType;
    public String clientId;
    public Long operatorId;
    public Long listingTaskId;
    public LocalDateTime reviewDeadlineAt;
    public LocalDateTime reviewEscalatedAt;
    public LocalDateTime reviewedAt;
    public Long reviewerId;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
