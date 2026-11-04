-- 归属：notification。后台维护事件映射（管理后台 #15，变更 iteration-5 #246）：条件更新用的版本号；operator 记最后修改人。
ALTER TABLE event_template_mapping
  ADD COLUMN version    INT    NOT NULL DEFAULT 0 COMMENT '条件更新',
  ADD COLUMN updated_by BIGINT NULL;
