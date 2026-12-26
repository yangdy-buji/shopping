-- 归属：fulfillment。包裹的实际运费（变更 cn-#126）：揽收后向打单的物流提供方查，差额进 cost_adjustment。只前向兼容。
ALTER TABLE `package`
  ADD COLUMN actual_cost DECIMAL(18,2) NULL COMMENT '承运商已出账的实际运费合计，币种同 currency；空为还没查到',
  ADD COLUMN charged_weight_oz DECIMAL(12,2) NULL COMMENT '承运商计费重量（盎司）',
  ADD COLUMN actual_cost_at DATETIME(3) NULL COMMENT '实际运费入账时间；非空即不再查',
  ADD COLUMN cost_query_attempts INT NOT NULL DEFAULT 0 COMMENT '查实际运费的次数，到上限不再查',
  ADD COLUMN cost_next_query_at DATETIME(3) NULL COMMENT '下次查实际运费的时间；空为按揽收时间算',
  ADD KEY idx_cost_query (provider, actual_cost_at, picked_up_at);
