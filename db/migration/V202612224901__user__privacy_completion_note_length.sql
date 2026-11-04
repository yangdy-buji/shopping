-- 归属：user（privacy_request）。切片 W2F（变更 iteration-5 #280）：完成说明汇总各模块保留原因进回执邮件，处理模块增多后 500 字符会把回执截成半句。
-- 只加长（VARCHAR 长度字节数不变，MySQL 原地完成）；旧版本应用仍按 500 截断写入，不受影响。
-- migration-compat: allow 只加长 VARCHAR，N−1 版本可继续读写
ALTER TABLE privacy_request MODIFY COLUMN completion_note VARCHAR(4000) NULL COMMENT '完成说明（含保留例外摘要），回执邮件使用';
