package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** service_capacity_slot 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("service_capacity_slot")
public class ServiceCapacitySlotRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long providerId;
    public LocalDate serviceDate;
    public String windowCode;
    public LocalTime windowStart;
    public LocalTime windowEnd;
    public Integer capacity;
    public Integer held;
    public Integer booked;
    public String status;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
