package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("hot_search_term")
public class HotSearchTermRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String term;
    public String source;
    public Integer sort;
    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public String status;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
