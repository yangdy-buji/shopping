-- 归属：growth。中国站微信群“群选”（cn-#167）：一期挑几件在售商品，做成小程序页与分享卡片发到微信群。只加表。
--   grw_group_sale：一期群选；到 ends_at 即视为结束（读时判定，不靠定时任务）。商品价格不存，页面一律取现价；
--                   card_snapshot 只记生成卡片图时的商品与价格，用来提示“价格变了，要重新生成卡片图”。
--   grw_group_sale_channel：一个微信群一条，各有分享码，按码统计打开与下单。
--   grw_group_sale_order / _order_line：从群选页下的子单；付款、退款由交易与售后事件回写。不存买家身份。
CREATE TABLE grw_group_sale (
  id              BIGINT         NOT NULL COMMENT '雪花 id',
  title           VARCHAR(60)    NOT NULL,
  message_text    VARCHAR(500)   NULL COMMENT '发群时一起发的文字',
  product_ids     JSON           NOT NULL COMMENT '商品 id，按展示顺序',
  card_image_url  VARCHAR(512)   NULL COMMENT '分享卡片图（5:4，公开前缀）',
  card_snapshot   VARCHAR(500)   NULL COMMENT '生成卡片图时的商品与价格',
  ends_at         DATETIME(3)    NOT NULL,
  status          VARCHAR(16)    NOT NULL COMMENT 'DRAFT / PUBLISHED / ENDED',
  published_at    DATETIME(3)    NULL,
  created_by      BIGINT         NOT NULL,
  version         INT            NOT NULL DEFAULT 0,
  created_at      DATETIME(3)    NOT NULL,
  updated_at      DATETIME(3)    NOT NULL,
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '微信群群选（cn-#167）';

CREATE TABLE grw_group_sale_channel (
  id          BIGINT       NOT NULL COMMENT '雪花 id',
  sale_id     BIGINT       NOT NULL COMMENT 'grw_group_sale.id',
  code        VARCHAR(16)  NOT NULL COMMENT '分享码（小程序页面参数）',
  name        VARCHAR(40)  NOT NULL COMMENT '群名称，只在后台显示',
  open_count  BIGINT       NOT NULL DEFAULT 0 COMMENT '页面打开次数',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_group_channel_code (code),
  UNIQUE KEY uk_grw_group_channel_name (sale_id, name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '群选的微信群（cn-#167）';

CREATE TABLE grw_group_sale_order (
  order_no         VARCHAR(32)    NOT NULL COMMENT '子单号',
  parent_order_no  VARCHAR(32)    NOT NULL,
  sale_id          BIGINT         NOT NULL,
  channel_id       BIGINT         NOT NULL,
  pay_amount       DECIMAL(18,2)  NULL,
  refunded_amount  DECIMAL(18,2)  NOT NULL DEFAULT 0,
  currency         CHAR(3)        NULL,
  paid_at          DATETIME(3)    NULL COMMENT '付款时间；空 = 没付款，不进统计与购买记录',
  created_at       DATETIME(3)    NOT NULL,
  PRIMARY KEY (order_no),
  KEY idx_grw_group_order_sale (sale_id, channel_id),
  KEY idx_grw_group_order_channel (channel_id, paid_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '从群选下的子单（cn-#167）';

CREATE TABLE grw_group_sale_order_line (
  item_id            BIGINT         NOT NULL COMMENT '订单行 id',
  order_no           VARCHAR(32)    NOT NULL,
  title              VARCHAR(255)   NOT NULL,
  quantity           DECIMAL(18,3)  NOT NULL,
  refunded_quantity  DECIMAL(18,3)  NOT NULL DEFAULT 0,
  PRIMARY KEY (item_id),
  KEY idx_grw_group_line_order (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '群选子单的商品行（cn-#167）';
