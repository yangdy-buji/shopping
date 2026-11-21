-- 归属：agent（平台 SPI 计划 N2，设计变更 platform-spi #520–#539）。AI 自动化页「自动化分级」「智能体架构 → 组成」「护栏」。
--   agt_action_def：动作登记（启动时由各 AgentAction bean 写入 / 刷新：名称、可否回滚、对外可见、风险四问、限额键）。
--   agt_action_policy：动作 × 业务身份的级别（L0–L3）、限额（JSON，键由动作定义）与影子模式；查找时沿业务身份树从自身到根取第一条，
--                      级别与限额作为一条策略整体继承（不按键合并，待定 N2-1）；都没有为 L0。
--   agt_action_run：每次提交一行（幂等键唯一），记录生效级别与来源、输入、试运行结果、执行结果、回滚句柄与状态。
--   agt_inbox_item：管理后台「待我处理」：每个需要人看的提交一条（只建议 / 待批准 / 已自动执行的通知）。
--   agt_action_counter：限额计数（按动作、业务身份、计数对象、窗口条件累加；窗口按洛杉矶业务日 / 业务周）。
-- 时间一律 UTC DATETIME(3)。输入只放内部 id 与业务字段（调用方不得放个人信息，见 PiiGuard 规则），依据只存 SHA-256 与摘要。
CREATE TABLE agt_action_def (
  action_code         VARCHAR(64)   NOT NULL,
  name                VARCHAR(128)  NOT NULL COMMENT '后台显示名',
  rollbackable        TINYINT       NOT NULL DEFAULT 0 COMMENT '是否有回滚句柄（一键撤销）',
  external_visible    TINYINT       NOT NULL DEFAULT 0 COMMENT '对外可见（买家看得到）',
  risk_irreversible   TINYINT       NOT NULL DEFAULT 0 COMMENT '风险四问：做了收不回 = 1',
  risk_money          TINYINT       NOT NULL DEFAULT 0 COMMENT '风险四问：单次金额超上限或不封顶 = 1',
  risk_buyer_visible  TINYINT       NOT NULL DEFAULT 0 COMMENT '风险四问：买家看得到 = 1',
  risk_legal          TINYINT       NOT NULL DEFAULT 0 COMMENT '风险四问：有法律或平台规则风险 = 1',
  limit_keys          JSON          NOT NULL COMMENT '动作支持的限额键与类型 {"perDay":"COUNT_PER_DAY",...}',
  created_at          DATETIME(3)   NOT NULL,
  updated_at          DATETIME(3)   NOT NULL,
  PRIMARY KEY (action_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 动作登记（启动时由代码写入）';

CREATE TABLE agt_action_policy (
  id          BIGINT        NOT NULL,
  action_code VARCHAR(64)   NOT NULL,
  biz_code    VARCHAR(64)   NOT NULL COMMENT '业务身份编码；子身份未配置时沿身份树取父身份的整条策略',
  level       VARCHAR(4)    NOT NULL COMMENT 'L0 只建议 / L1 自动准备 / L2 限额自动 / L3 自主',
  limits      JSON          NOT NULL COMMENT '限额 {键: 数值}，键由动作定义；缺省的键不限',
  shadow      TINYINT       NOT NULL DEFAULT 0 COMMENT '影子模式：按 L2 逻辑试跑只记录、不执行',
  changed_by  BIGINT        NOT NULL,
  changed_at  DATETIME(3)   NOT NULL,
  version     INT           NOT NULL DEFAULT 0,
  created_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_action_biz (action_code, biz_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 动作级别与限额（动作 × 业务身份）';

CREATE TABLE agt_action_run (
  id                  BIGINT         NOT NULL,
  action_code         VARCHAR(64)    NOT NULL,
  biz_code            VARCHAR(64)    NOT NULL,
  idempotency_key     VARCHAR(128)   NOT NULL,
  source              VARCHAR(64)    NOT NULL COMMENT 'ROLE:<角色> / USER:<员工 id>',
  ai_call_id          BIGINT         NULL COMMENT '产生本动作的 agt_ai_call.id',
  evidence_hash       CHAR(64)       NULL COMMENT '依据全文 SHA-256',
  evidence_summary    VARCHAR(500)   NULL COMMENT '依据摘要（前 200 字）',
  tainted             TINYINT        NOT NULL DEFAULT 0 COMMENT '读过外部文本（提示注入护栏：不得高于 L1）',
  input_json          JSON           NOT NULL,
  executed_input_json JSON           NULL COMMENT '修改后批准时实际执行的输入',
  level               VARCHAR(4)     NOT NULL COMMENT '本次实际按哪个级别处理（总开关、外部文本、超限额降级后）',
  policy_level        VARCHAR(4)     NOT NULL COMMENT '策略配置的级别',
  level_source        VARCHAR(64)    NOT NULL DEFAULT '' COMMENT '策略取自哪个业务身份；空 = 未配置（L0）',
  flags               VARCHAR(128)   NOT NULL DEFAULT '' COMMENT 'KILL_SWITCH / TAINTED / OVER_LIMIT / SHADOW / EXECUTION_FAILED，逗号分隔',
  target              VARCHAR(128)   NOT NULL DEFAULT '' COMMENT '动作对象（如 product:123）',
  dry_run_json        JSON           NULL,
  validation_error    VARCHAR(255)   NULL,
  result_json         JSON           NULL,
  rollback_handle     JSON           NULL,
  auto_executed       TINYINT        NOT NULL DEFAULT 0,
  shadow_decision     VARCHAR(16)    NULL COMMENT '影子模式下人的决定与自动执行是否一致：AGREE / DISAGREE',
  status              VARCHAR(16)    NOT NULL COMMENT 'REJECTED（校验不过）/ SUGGESTED / PENDING / SHADOWED / EXECUTED / DISCARDED / ROLLED_BACK',
  executed_by         BIGINT         NULL COMMENT '0 = 自动执行',
  executed_at         DATETIME(3)    NULL,
  rolled_back_by      BIGINT         NULL,
  rolled_back_at      DATETIME(3)    NULL,
  version             INT            NOT NULL DEFAULT 0,
  created_at          DATETIME(3)    NOT NULL,
  updated_at          DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotency (idempotency_key),
  KEY idx_action_status (action_code, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 动作提交与执行记录';

CREATE TABLE agt_inbox_item (
  id                    BIGINT        NOT NULL,
  run_id                BIGINT        NOT NULL,
  action_code           VARCHAR(64)   NOT NULL,
  biz_code              VARCHAR(64)   NOT NULL,
  type                  VARCHAR(16)   NOT NULL COMMENT 'SUGGESTION（只建议）/ PREPARED（待批准）/ EXECUTED（已自动执行的通知）',
  status                VARCHAR(16)   NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / NOTICE',
  level                 VARCHAR(4)    NOT NULL,
  level_source          VARCHAR(64)   NOT NULL DEFAULT '',
  flags                 VARCHAR(128)  NOT NULL DEFAULT '',
  target                VARCHAR(128)  NOT NULL DEFAULT '',
  summary               VARCHAR(500)  NULL COMMENT '依据摘要',
  impact                VARCHAR(500)  NULL COMMENT '预期影响（试运行摘要）',
  reject_reason         VARCHAR(16)   NULL COMMENT 'WRONG / NOT_NOW / POLICY / OTHER',
  reject_note           VARCHAR(255)  NULL,
  decided_by            BIGINT        NULL,
  decided_at            DATETIME(3)   NULL,
  approved_without_edit TINYINT       NULL COMMENT '采纳率统计：批准时未修改 = 1',
  version               INT           NOT NULL DEFAULT 0,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_run (run_id),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 收件箱（后台「待我处理」）';

CREATE TABLE agt_action_counter (
  action_code   VARCHAR(64)    NOT NULL,
  biz_code      VARCHAR(64)    NOT NULL,
  scope_key     VARCHAR(128)   NOT NULL COMMENT '计数对象：空 = 整个动作；按对象的限额为对象键（如 product:123）',
  window_kind   VARCHAR(8)     NOT NULL COMMENT 'DAY（洛杉矶业务日）/ WEEK（洛杉矶业务周，周一起）',
  window_start  DATE           NOT NULL,
  used_count    INT            NOT NULL DEFAULT 0,
  used_amount   DECIMAL(18,2)  NOT NULL DEFAULT 0,
  updated_at    DATETIME(3)    NOT NULL,
  PRIMARY KEY (action_code, biz_code, scope_key, window_kind, window_start)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 动作限额计数（自动执行与影子试跑占用）';

-- 预置策略：改商品标题在自营身份上 L1（买家看得到，风险四问有一项高，起始级别不超过 L1）。限额按 AI 自动化页「每个商品每周最多一次」。
INSERT INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(1, 'product.title.update', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 20, 'perProductPerWeek', 1), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));
