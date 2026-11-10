package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("cms_page_version")
public class CmsPageVersionRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long pageId;
    public Integer versionNo;
    public String title;
    public String body;
    public String changeSummary;
    public Boolean materialChange;
    public LocalDateTime effectiveAt;
    public String status;
    public LocalDateTime effectiveAnnouncedAt;
    public Long publishedBy;
    public LocalDateTime publishedAt;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
