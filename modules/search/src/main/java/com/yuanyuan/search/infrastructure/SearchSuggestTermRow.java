package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("search_suggest_term")
public class SearchSuggestTermRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String term;

    public String action;

    public Long targetCategoryId;
    public Integer weight;
    public String status;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
