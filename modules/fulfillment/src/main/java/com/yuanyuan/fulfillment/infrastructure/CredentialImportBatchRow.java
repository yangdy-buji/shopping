package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** credential_import_batch 行（凭证导入批次；迭代 5 切片 5A）。 */
@TableName("credential_import_batch")
public class CredentialImportBatchRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public Long offerId;
    public String batchNo;
    public Integer imported;
    public Integer duplicates;
    public Integer rejected;
    public Long operatorId;
    public LocalDateTime createdAt;
}
