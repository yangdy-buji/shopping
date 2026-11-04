package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** service_technician 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("service_technician")
public class ServiceTechnicianRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long providerId;
    public String name;
    public byte[] phoneCipher;
    public String phoneMasked;
    public Long userId;
    public String skills;
    public String homeZip;
    public Integer dailyCapacity;
    public String status;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
