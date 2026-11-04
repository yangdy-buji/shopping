-- 归属：product（切片 U4，变更 iteration-5 #270–#272、#274）。技能包发布记录（设计表 listing_skill_release，追加快照位置、公网根地址、驳回、废弃人与下载量）；
-- 发品审核超时只告警一次的标记（设计“超时与定时任务”ReviewDeadlineJob）。
CREATE TABLE listing_skill_release (
  id             BIGINT       NOT NULL PRIMARY KEY,
  version        VARCHAR(16)  NOT NULL COMMENT '语义化版本 1.5.0',
  major          INT          NOT NULL,
  spec_version   VARCHAR(32)  NOT NULL COMMENT 'listing-md/v1',
  archive_key    VARCHAR(255) NOT NULL COMMENT '不可变快照 zip 的对象 key（私有前缀 listing-skill/，含 sha256）',
  archive_sha256 CHAR(64)     NOT NULL,
  base_url       VARCHAR(255) NOT NULL COMMENT '快照内文档使用的公网根地址',
  changelog      TEXT         NOT NULL COMMENT 'CHANGELOG 中本版本的段落',
  status         VARCHAR(16)  NOT NULL COMMENT 'STAGED / PUBLISHED / REJECTED / DEPRECATED',
  published_by   BIGINT       NOT NULL COMMENT '发布人（暂存即发起发布）',
  approved_by    BIGINT       NULL     COMMENT '复核人，须与发布人不同',
  rejected_by    BIGINT       NULL,
  reject_note    VARCHAR(512) NULL,
  deprecated_by  BIGINT       NULL,
  published_at   DATETIME(3)  NULL,
  deprecated_at  DATETIME(3)  NULL,
  download_count BIGINT       NOT NULL DEFAULT 0 COMMENT '应用直接托管时的 zip 与 SKILL.md 请求数；上 CDN 后改看访问日志',
  row_version    INT          NOT NULL DEFAULT 0,
  created_at     DATETIME(3)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_version (version),
  KEY idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '技能包与规范发布记录';

ALTER TABLE listing_submission
  ADD COLUMN review_escalated_at DATETIME(3) NULL COMMENT '审核超时已告警的时间（每个提交只告警一次）';
