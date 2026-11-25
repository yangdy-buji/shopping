-- 归属：chat。B2B 贸易站步 4（设计 22-B2B 贸易站 §7）：AI 接待的认领与轮数、总结去重、译文标记。
--   ai_claim_*：一轮 AI 回答的认领（条件更新，防双答）；认领的是买家消息序号，买家又发消息即可被新一轮取代。过期由 chat.route 扫描重排。
--   ai_*、summary_*、translation_rev 只由各自的条件更新写，不在会话整行写回里。
ALTER TABLE chat_session
  ADD COLUMN ai_claim_seq      INT          NOT NULL DEFAULT 0 COMMENT '正在回答（或最近一次回答）的买家消息序号',
  ADD COLUMN ai_claim_try      INT          NOT NULL DEFAULT 0 COMMENT '对 ai_claim_seq 的第几次尝试',
  ADD COLUMN ai_claim_until    DATETIME(3)  NULL COMMENT '认领有效期；过期可重新认领',
  ADD COLUMN ai_turns          INT          NOT NULL DEFAULT 0 COMMENT '本会话已用的 AI 轮数（按认领计）',
  ADD COLUMN ai_blocked_until  DATETIME(3)  NULL COMMENT '访客当日轮数用完，这之前不再由 AI 接待',
  ADD COLUMN summary_seq       INT          NOT NULL DEFAULT 0 COMMENT '最新总结覆盖到的消息序号',
  ADD COLUMN summary_due_at    DATETIME(3)  NULL COMMENT '待做总结的时间；没有为 NULL',
  ADD COLUMN summary_req       INT          NOT NULL DEFAULT 0 COMMENT '登记总结的次数；做的途中又登记的不被清掉',
  ADD COLUMN summary_tries     INT          NOT NULL DEFAULT 0 COMMENT '本次待做总结已失败的次数',
  ADD COLUMN translation_rev   INT          NOT NULL DEFAULT 0 COMMENT '译文补写的次数；坐席连接据此重推',
  ADD KEY idx_chat_session_summary_due (summary_due_at);

ALTER TABLE chat_message
  ADD COLUMN translation_rev    INT         NOT NULL DEFAULT 0 COMMENT '补写译文（或标注失败）时的会话 translation_rev；没补写过为 0',
  ADD COLUMN translation_failed TINYINT     NOT NULL DEFAULT 0 COMMENT '1 = 需要译文而翻译失败，显示原文';

ALTER TABLE chat_visitor
  ADD COLUMN ai_on     DATE  NULL COMMENT 'ai_turns 计的 UTC 日',
  ADD COLUMN ai_turns  INT   NOT NULL DEFAULT 0 COMMENT '当日已用的 AI 轮数';

ALTER TABLE chat_summary
  ADD UNIQUE KEY uk_chat_summary_upto (session_id, upto_seq);
