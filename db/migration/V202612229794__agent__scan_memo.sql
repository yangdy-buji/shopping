-- 全局 review H13（变更 iteration-5 #819）：扫描型触发器（评价审核、供应链工单分诊、对账差异解释、索赔起草）对“模型判定不提交”
-- 和“调用失败”的对象没有留痕，每轮都会对同一条重新调模型。这里记下每个幂等键最近一次没有产生动作的结果。
CREATE TABLE agt_scan_memo (
  id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  memo_key    VARCHAR(128) NOT NULL COMMENT '与动作幂等键相同，如 review.moderate:<评价 id>',
  skill       VARCHAR(64)  NOT NULL,
  outcome     VARCHAR(16)  NOT NULL COMMENT 'NO_ACTION（模型判定不提交，不再重试）/ ERROR（调用或校验失败，限次重试）',
  attempts    INT          NOT NULL DEFAULT 1,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_key (memo_key),
  KEY idx_updated (updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI 扫描触发器：没有产生动作的判定记录';
