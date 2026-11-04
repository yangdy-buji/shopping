package com.yuanyuan.product.infrastructure.listing;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** listing_skill_release 行（切片 U4）。version 是语义化版本，乐观锁列为 row_version。 */
@TableName("listing_skill_release")
public class ListingSkillReleaseRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String version;
    public Integer major;
    public String specVersion;
    public String archiveKey;
    public String archiveSha256;
    public String baseUrl;
    public String changelog;
    public String status;
    public Long publishedBy;
    public Long approvedBy;
    public Long rejectedBy;
    public String rejectNote;
    public Long deprecatedBy;
    public LocalDateTime publishedAt;
    public LocalDateTime deprecatedAt;
    public Long downloadCount;
    public Integer rowVersion;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
