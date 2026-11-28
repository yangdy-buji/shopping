-- 归属：user（admin_role）。变更 5-#795（用户 2026-11-28 决定，staging 走查 AI1 / FC-5）：按 5-#771–#775 的做法只追加不存在的权限点，
-- 已被改成全部权限（"*"）的角色不动。
-- 1) 客服（id 4）与客服主管（id 7）追加 agent:inbox：处理 AI 起草的客服回复；范围只限客服类条目（cs.*、review.reply），由应用按
--    是否持有 agent:inbox-all 判定（InboxScope）。
-- 2) 自营运营（id 2）追加 agent:inbox-all：继续看全部类别并收 AI 日报（新权限点，原来只靠 agent:inbox 就看全部）。
-- 3) 客服与客服主管追加 review:reply（评价回复）。
-- 4) 客服主管追加 fulfillment:voucher:redeem（核销台；主管应是客服的超集，客服在 #13/#48/#91 加了核销台，主管当时没跟上）。
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'agent:inbox'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (4, 7) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"agent:inbox"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'agent:inbox-all'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 2 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"agent:inbox-all"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'review:reply'), updated_at = UTC_TIMESTAMP(3)
 WHERE id IN (4, 7) AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"review:reply"') AND NOT JSON_CONTAINS(permissions, '"*"');
UPDATE admin_role SET permissions = JSON_ARRAY_APPEND(permissions, '$', 'fulfillment:voucher:redeem'), updated_at = UTC_TIMESTAMP(3)
 WHERE id = 7 AND preset = 1 AND NOT JSON_CONTAINS(permissions, '"fulfillment:voucher:redeem"') AND NOT JSON_CONTAINS(permissions, '"*"');
