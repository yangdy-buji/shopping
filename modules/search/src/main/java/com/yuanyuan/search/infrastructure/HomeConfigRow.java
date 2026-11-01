package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("home_config")
public class HomeConfigRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String page;
    public String floorType;
    public String title;
    /** JSON 文本。 */
    public String content;

    public Integer sort;
    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public String status;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
