-- 归属：user（客服 §3.1、用户“服务接口”：外部客服工具 webhook 只带邮箱哈希时按哈希识别买家；一期收尾 A8，设计变更 iteration-4 #310）。
-- 前向兼容：新增存储型生成列 email_hash = SHA-256(email)（email 已小写存储，与 common Hashes.emailHash 的小写去空白一致），
-- 由数据库维护，应用写入路径不变；注销匿名化把 email 置空后该列随之为空。
ALTER TABLE `user`
  ADD COLUMN email_hash CHAR(64) GENERATED ALWAYS AS (SHA2(email, 256)) STORED COMMENT '邮箱 SHA-256（生成列），按哈希查账号',
  ADD KEY idx_email_hash (email_hash);
