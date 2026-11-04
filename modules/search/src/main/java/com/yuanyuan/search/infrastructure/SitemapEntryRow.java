package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("sitemap_entry")
public class SitemapEntryRow {
    @TableId(type = IdType.INPUT)
    public Long familyId;

    public String slug;
    public String state;
    public LocalDateTime lastmod;
    public LocalDateTime retiredAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
