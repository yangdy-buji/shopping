-- 归属：merchant。商家资料定期复核（iteration-5 #1069）：到期提醒，逾期不确认就暂停经营。
ALTER TABLE seller
  ADD COLUMN profile_confirmed_at DATETIME(3) NULL COMMENT '最近一次审核通过或商家确认资料没变的时间',
  ADD COLUMN profile_reminded_at  DATETIME(3) NULL COMMENT '本轮复核最近一次提醒的时间，确认后清空',
  ADD COLUMN suspend_reason       VARCHAR(16) NULL COMMENT 'OPERATOR 运营暂停 / PROFILE_REVIEW 资料逾期没确认';

UPDATE seller s
   SET s.profile_confirmed_at = COALESCE((SELECT MAX(a.reviewed_at) FROM seller_application a
                                           WHERE a.seller_id = s.id AND a.status = 'APPROVED'), s.updated_at)
 WHERE s.type = 'THIRD_PARTY' AND s.status IN ('ACTIVE', 'SUSPENDED');

UPDATE seller SET suspend_reason = 'OPERATOR' WHERE type = 'THIRD_PARTY' AND status = 'SUSPENDED';
