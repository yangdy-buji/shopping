package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("search_term_rule")
public class SearchTermRuleRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String query;

    public String action;
    /** JSON 文本。 */
    public String payload;

    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public String status;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
