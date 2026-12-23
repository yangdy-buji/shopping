-- 快递鸟上线前修改（cn-#93）
-- 打单失败时供应商给出的说明（接入包已去掉个人信息），给后台看；随 label_fail_reason 写入与清空
ALTER TABLE delivery_order
  ADD COLUMN label_fail_detail VARCHAR(200) NULL COMMENT '供应商给出的打单失败说明（已去掉个人信息）' AFTER label_fail_reason;

-- 留存的面单文件：快递鸟的顺丰面单只在下单后 24 小时内取得到，打单后即取回保存
CREATE TABLE package_label_file (
  package_no  VARCHAR(32)  NOT NULL PRIMARY KEY,
  content     MEDIUMBLOB   NOT NULL COMMENT '面单 PDF，应用层 AES-GCM 加密（含收件地址）',
  created_at  DATETIME(3)  NOT NULL,
  expires_at  DATETIME(3)  NOT NULL,
  KEY idx_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '留存的面单文件（30 天后清理）';
