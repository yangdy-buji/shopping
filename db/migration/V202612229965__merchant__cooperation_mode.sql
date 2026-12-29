-- 归属：merchant（seller）。商家合作模式（多商家，变更 iteration-5 #1063）；现有一行是自营。
ALTER TABLE seller
  ADD COLUMN cooperation_mode VARCHAR(16) NOT NULL DEFAULT 'SELF' COMMENT 'SELF 自营 / CONSIGNMENT 联营 / MARKETPLACE 平台入驻';
