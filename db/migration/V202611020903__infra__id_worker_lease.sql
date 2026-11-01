-- 归属：infra（雪花 id 的 worker id 租约，总纲 §11“主键与单号”）。
-- 1024 个 worker id（MyBatis-Plus Sequence：workerId 5 位 + datacenterId 5 位）预先建好；
-- 实例启动时用数据库时间抢一个已过期的租约，每分钟续约，停机时释放。续约失败到租约过期前即停止发号。
CREATE TABLE id_worker_lease (
  worker_id   SMALLINT     NOT NULL COMMENT '0–1023：workerId = id & 31，datacenterId = id >> 5',
  instance_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '持有实例（主机名 + 随机串）',
  lease_until DATETIME(3)  NOT NULL COMMENT '租约到期（UTC，数据库时间）',
  acquired_at DATETIME(3)  NULL,
  version     INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (worker_id),
  KEY idx_lease_until (lease_until)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '雪花 id worker 租约';

INSERT INTO id_worker_lease (worker_id, lease_until)
WITH RECURSIVE d (n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM d WHERE n < 31)
SELECT a.n * 32 + b.n, '1970-01-01 00:00:00.000' FROM d a CROSS JOIN d b;
