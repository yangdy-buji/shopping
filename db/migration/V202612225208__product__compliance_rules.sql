-- 归属：product。功能收尾 C（变更 iteration-5 #368–#373）：合规规则库（版本化发布，发布人 ≠ 复核人）与已上架商品巡检。
-- 第 1 版内容 = 内置词表逐字迁入（ContentRules.builtinContent，app 集成测试比对），上线不改变发品校验结果。
CREATE TABLE compliance_rule_set (
  id            BIGINT       NOT NULL PRIMARY KEY,
  rule_version  INT          NOT NULL COMMENT '规则版本号，递增',
  status        VARCHAR(16)  NOT NULL COMMENT 'DRAFT / PENDING_REVIEW / PUBLISHED / SUPERSEDED / REJECTED',
  content       JSON         NOT NULL COMMENT '{rules, capsAllowed, categoryWarnings, shipDefaults}',
  note          VARCHAR(512) NULL,
  created_by    BIGINT       NOT NULL,
  submitted_by  BIGINT       NULL,
  reviewed_by   BIGINT       NULL,
  published_at  DATETIME(3)  NULL,
  version       INT          NOT NULL DEFAULT 0,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_rule_version (rule_version),
  KEY idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '合规规则库版本';

CREATE TABLE compliance_inspection_case (
  id            BIGINT       NOT NULL PRIMARY KEY,
  offer_id      BIGINT       NOT NULL,
  product_id    BIGINT       NOT NULL,
  title         VARCHAR(255) NOT NULL DEFAULT '',
  rule_version  INT          NOT NULL,
  hits          JSON         NOT NULL COMMENT '[{ruleCode, kind, field, matched}]',
  hit_hash      CHAR(64)     NOT NULL,
  status        VARCHAR(16)  NOT NULL COMMENT 'OPEN / DELISTED / REJECTED / WHITELISTED / CLEARED',
  note          VARCHAR(512) NULL,
  handled_by    BIGINT       NULL,
  handled_at    DATETIME(3)  NULL,
  version       INT          NOT NULL DEFAULT 0,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_offer_hash (offer_id, hit_hash),
  KEY idx_status (status, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '已上架商品巡检案件';

CREATE TABLE compliance_whitelist (
  id          BIGINT       NOT NULL PRIMARY KEY,
  offer_id    BIGINT       NOT NULL,
  rule_code   VARCHAR(64)  NOT NULL,
  matched     VARCHAR(191) NOT NULL,
  reason      VARCHAR(512) NULL,
  created_by  BIGINT       NOT NULL,
  created_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_white (offer_id, rule_code, matched)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '巡检白名单：同一 offer 同一规则同一命中不再开案';

INSERT INTO compliance_rule_set (id, rule_version, status, content, note, created_by, published_at, version, created_at, updated_at) VALUES
  (1, 1, 'PUBLISHED', '{"rules":[{"code":"builtin.price","kind":"PRICE","matchType":"REGEX","pattern":"\\\\$\\\\s?\\\\d[\\\\d,]*(?:\\\\.\\\\d{1,2})?|\\\\b\\\\d[\\\\d,]*(?:\\\\.\\\\d{1,2})?\\\\s?(?:usd|dollars?|cents?|bucks)\\\\b|\\\\b\\\\d+(?:\\\\.\\\\d+)?\\\\s?¢|\\\\b\\\\d{1,3}\\\\s?%\\\\s?off\\\\b|\\\\b(?:on sale|for sale|sale price|discount(?:ed)?|coupons?|promo(?:tion)?(?: code)?|clearance|free shipping|limited[- ]time|deal of the day|best price|lowest price|cheapest|bogo|buy one,? get one|save \\\\d+|special offer|price drop)\\\\b"},{"code":"builtin.health-phrase","kind":"HEALTH_PHRASE","matchType":"REGEX","pattern":"\\\\b(fda[- ]?(approved|certified|registered|cleared)|clinically (proven|tested)|doctor[- ]recommended|medical[- ]grade|epa[- ]approved|cures?\\\\b|kills? (99(\\\\.9+)?% of )?(germs|viruses|bacteria)|anti[- ]?(viral|cancer|aging cure))"},{"code":"builtin.health-verb","kind":"HEALTH_VERB","matchType":"REGEX","pattern":"\\\\b(treats?|treating|treatment of|prevents?|preventing|heals?|healing|relieves?|relief from|reverses?|diagnos(e|es|is))\\\\b"},{"code":"builtin.disease","kind":"DISEASE","matchType":"REGEX","pattern":"\\\\b(diseases?|cancer|diabetes|covid(-19)?|coronavirus|flu|influenza|infections?|arthritis|asthma|depression|anxiety disorder|hypertension|alzheimer''?s|insomnia|obesity|acne|eczema|psoriasis|allerg(y|ies)|virus(es)?)\\\\b"},{"code":"builtin.prohibited","kind":"PROHIBITED","matchType":"REGEX","pattern":"(#\\\\s?1\\\\b|\\\\bnumber (?:one|1)\\\\b|\\\\bbest[- ]?sell(?:er|ers|ing)\\\\b|\\\\btop[- ](?:rated|selling)\\\\b|(?<!\\\\bfor )\\\\bbest\\\\b(?![- ]?sell)(?!\\\\s+(?:results?|suited|used|before)\\\\b)|\\\\bgreatest\\\\b|\\\\bfinest\\\\b|\\\\bguarantee[sd]?\\\\b|\\\\brisk[- ]free\\\\b|\\\\bamazon''?s choice\\\\b|\\\\breplica\\\\b|\\\\bknock[- ]?off\\\\b|\\\\bcounterfeit\\\\b|\\\\bhottest\\\\b|\\\\bmiracle\\\\b)"}],"capsAllowed":["AAAA","AMD","AMOLED","ANSI","ASIN","ASTM","ATSC","AWG","AZERTY","BIOS","CMYK","CPSIA","CSA","DDR4","DDR5","DLSS","DPI","DSLR","ENERGY","EPEAT","FSC","GDDR","GTIN","HDCP","HDMI","HEPA","IEEE","IPX4","IPX7","ISBN","ISO","JPEG","LIPO","LPDDR","MIDI","MPEG","NASA","NEMA","NIOSH","NOAA","NSF","NTSC","NVME","OLED","PCIE","PFAS","PFOA","QLED","QWERTY","QWERTZ","RoHS","SAE","SATA","SDHC","SDXC","STAR","UEFI","UHD","USPS","VESA","WIFI","WLAN"],"categoryWarnings":[],"shipDefaults":[]}',
   'Built-in rules migrated as the first version', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
