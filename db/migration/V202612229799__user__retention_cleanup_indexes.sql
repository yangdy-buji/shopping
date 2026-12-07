-- 全局 review 中优先级（变更 iteration-5 #834）：每日留存清理（PrivacyJobs）按时间删除，但这两张表没有以时间列开头的索引，
-- 每批 DELETE … LIMIT 1000 都要全表扫，表越大越慢、锁越久。补单列索引。
ALTER TABLE auth_session
  ADD KEY idx_expires (expires_at);
ALTER TABLE otp_challenge
  ADD KEY idx_created (created_at);
