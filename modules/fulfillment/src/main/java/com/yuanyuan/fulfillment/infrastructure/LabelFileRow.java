package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** package_label_file 行（public 字段，列名下划线自动映射）。 */
@TableName("package_label_file")
public class LabelFileRow {
    @TableId(type = IdType.INPUT)
    public String packageNo;

    /** 面单 PDF 密文（含收件地址）。 */
    public byte[] content;

    public LocalDateTime createdAt;
    public LocalDateTime expiresAt;
}
