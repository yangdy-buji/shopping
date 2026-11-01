-- 归属：infra（Spring Modulith 事件发布登记）。
-- 列与 Spring Modulith 2.1.2 自带 schema（events/jdbc/schemas/v2/schema-mysql.sql）一致，
-- 应用已关闭 Modulith 自动建表（spring.modulith.events.jdbc.schema-initialization.enabled=false），升级 Modulith 时须比对官方 schema。
-- 总纲 §11 的 event_publication DDL 注明“列以所用版本为准”，此处补充 v2 的 status / completion_attempts / last_resubmission_date。
-- 表名用大写 EVENT_PUBLICATION：Modulith 生成的 SQL 用大写表名，而 Linux 上的 MySQL（含 RDS，lower_case_table_names=0）
-- 表名区分大小写，Modulith 2.1.2 也没有改表名的配置项。这是框架表的例外，业务表一律小写。
CREATE TABLE EVENT_PUBLICATION (
  id                     VARCHAR(36)   NOT NULL,
  listener_id            VARCHAR(512)  NOT NULL,
  event_type             VARCHAR(512)  NOT NULL,
  serialized_event       VARCHAR(4000) NOT NULL,
  publication_date       TIMESTAMP(6)  NOT NULL,
  completion_date        TIMESTAMP(6)  NULL DEFAULT NULL,
  status                 VARCHAR(20)   NULL,
  completion_attempts    INT           NULL,
  last_resubmission_date TIMESTAMP(6)  NULL DEFAULT NULL,
  PRIMARY KEY (id),
  KEY event_publication_by_completion_date_idx (completion_date),
  KEY idx_incomplete (completion_date, publication_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '事件发布登记（Spring Modulith）';

-- 监听器幂等：同一事件对同一监听器只处理一次（与监听器的业务写入同一事务；总纲 §11）
CREATE TABLE consumed_event (
  event_id    VARCHAR(64) NOT NULL,
  consumer    VARCHAR(64) NOT NULL,
  consumed_at DATETIME(3) NOT NULL,
  PRIMARY KEY (event_id, consumer)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '事件消费记录（监听器幂等）';
