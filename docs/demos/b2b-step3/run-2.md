# B2B 步 3 演示（人工聊天）

运行号 3f94db，开始 2026-11-25T10:29:08Z，站点 http://localhost:8788，后台 http://localhost:8001，Mailpit http://127.0.0.1:8025

| 步骤 | 结果 | 秒 | 说明 |
| --- | --- | --- | --- |
| preflight | PASS | 0.08 | 站点 localhost、后台、Mailpit 可达；角色 32 / 33 在；选品 enamel-pin-set、pastel-gift-box；chat.ai 关；等待转留言 60s，没有坐席在线 |
| flags | PASS | 0.03 | chat.enabled 已打开；b2b.inquiry 已打开；b2b.account 已打开，站点 /config 已反映（0s）；chat.ai 保持关 |
| config | PASS | 0.04 | chatEnabled=true，aiEnabled=false，humanOnline=false，businessHours=无，turnstileSiteKey=无 |
| ip_probe | PASS | 1.2 | 站点转发了 CF-Connecting-IP：来源 A 第 21 次建会话 429，来源 B 仍 201（模拟访客经站点 Function 走） |
| staff | PASS | 1.63 | 建 sales1、sales2（角色 32）与 lead（33）：随机口令、绑定 TOTP、改初始密码；结束时停用（--keep 保留） |
| hours | PASS | 0.13 | 保存周一到周五 09:00–18:00（洛杉矶）→ /config 展示，旧版本再存 409，审计有记录；恢复后不展示 |
| message_only | PASS | 30.47 | 会话 CHG5CW2VNUIZUR：NEW → 首条消息后 MESSAGE_ONLY（系统消息 ['MESSAGE_SAVED', 'NO_AGENT']），重放同 seq；进“留言”“待跟进”队列，待办 CHAT_PENDING 1→2 链 /chat/desk，员工邮件到（含坐席台链接） |
| contact_card | PASS | 30.26 | 卡片提交 → 询盘 IQG5CW4IDPLM2T（同键重放同号）→ 商机 OPG5CW4IDPLM2R，会话挂到商机，会话状态 contactSubmitted；商机时间线类型 ['ASSIGNED', 'INQUIRY']；商机“原始对话”列表有该会话（1 条）；待跟进清除后待办 2→1 |
| login_bind | PASS | 0.38 | 确认链接登录 → current 回同一会话、访客凭证换发；旧凭证 204 / 404；登出后 current 204，绑定过的凭证匿名使用同样读不到 |
| inquiry_join | PASS | 0.53 | 聊天后提交表单询盘 IQG5CW65PHS5J8 → 商机 OPG5CW65PHS5J6，会话挂到该商机；商机“原始对话”能读原文（3 条）并写审计（带商机号）；别的业务员 404 |
| inquiry_after_card | PASS | 1.49 | 联系卡 IQG5CW66L9HNUS → 商机 OPG5CW66L9HNUQ；同一访客再交表单询盘 IQG5CW66PZARCY → 并入 OPG5CW66L9HNUQ（该商机下 2 条询盘），没有另建商机，会话仍挂 OPG5CW66L9HNUQ |
| agents_online | PASS | 0.04 | sales1、sales2 上线（后台线程每 30 秒心跳）：/agents 2 个，容量 5；站点 humanOnline=true |
| live | PASS | 1.71 | 排队 → sales1 接起（买家 SSE 收到 session 与 AGENT_JOINED）；5 个往返：坐席→买家 中位 6ms 最大 15ms，买家→坐席 中位 8ms 最大 9ms（含发送请求往返，买家侧经站点 Function）；未接起不能发；两侧 clientMessageId 重放各只出现一条；坐席台 buyerOnline=true |
| resume | PASS | 2.92 | 买家读到 seq 15 后断开，坐席发 3 条（[16, 17, 18]）：after=15、Last-Event-ID=15、轮询 after=15 都恰好收到这 3 条，不缺不重；重连后新消息只来一次；坐席侧断开期间买家 2 条，重连后补齐 [20, 21] |
| transfer_end_reopen | PASS | 0.23 | 买家看到的系统消息依次为 ['WAITING', 'AGENT_JOINED', 'CLOSED', 'REOPENED', 'WAITING', 'AGENT_JOINED', 'CLOSED']；sales1 → sales2 转交（不在线 / 不存在的目标被拒，转走后 sales1 不能发）；sales2 结束 → CLOSED，current 带 reopenUntil（7.00 天）；7 天内买家再发消息 → REOPENED、重新排队，sales1 接起，买家再关闭 204 |
| wait_timeout | PASS | 60.23 | 坐席在线不接起：WAITING_HUMAN 后 60s（配置 60s，路由任务 10s 一轮）转 MESSAGE_ONLY，系统消息 ['MESSAGE_SAVED', 'NO_AGENT', 'WAITING']，置待跟进 |
| takeover | PASS | 0.07 | MESSAGE_ONLY 的会话 sales2 接管 → HUMAN_ACTIVE，买家 SSE 收到；结束后（CLOSED，7 天内）sales1 再接管 → 重开并发言；AI 接管等步 4 |
| authz | PASS | 0.61 | 别的访客与没有访客凭证的访客：读消息、建 SSE、发消息、转人工、关闭、提交联系方式一律 404（404 里无正文）；sales2 读没接待过的会话原文 200 且写审计 chat:transcript:view，历史里看不到它，主管看得到；未登录读原文 401 / 403 |
| anonymize | PASS | 2.09 | 匿名化联系人 2125537402133057539：2s 内会话原文不再含买家原话与邮箱（3 条消息行保留） |
| forget | PASS | 0.25 | forget → 204、Cookie 清掉、current 204；旧凭证 current 204、读消息 404；再 forget 仍 204；后台会话与原文保留；演示会话由 sales1 接管并结束，不留在“留言”队列 |
