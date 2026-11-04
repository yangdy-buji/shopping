package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("cms_page")
public class CmsPageRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String slug;
    public String type;
    public String title;
    public String category;
    public Integer sortOrder;
    public String status;
    public Integer version;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
