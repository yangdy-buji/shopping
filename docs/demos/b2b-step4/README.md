# B2B 步 4（AI 接待）演示记录

状态：脚本已写好，等 dev 部署后运行（结果待补）。

## 运行方式

```
SITE_DIR=/Users/admin/works/voyageseek-wt/demo scripts/b2b/run_local_site.sh start
python3 -u scripts/b2b/b2b_flows.py step4 --report docs/demos/b2b-step4/run-1
node scripts/b2b/chat_walk.mjs --ai --out docs/demos/b2b-step4/shots --report docs/demos/b2b-step4/chat-walk.json
SITE_DIR=... scripts/b2b/run_local_site.sh stop
```

- dev 的 AI 走 claude-mock，不切真实接口、不读任何 key。两个脚本都会打开 `agent.ai`、`chat.enabled`、`chat.ai`、`chat.translate`、`b2b.inquiry`、`b2b.account`，`agent.suggest-only` 若开着先关，结束全部恢复原值。
- `turn_limit` 用后台把 `chat.ai.session-turns` 临时调到 2 再恢复；权限被拦就记 SKIPPED 并写明。
- `ai_review`（复核拦下 → 固定文案）在 mock 下买家侧触发不了（mock 的回答不回显买家文字，`MOCK-COMMITMENT` 进不了 `<answer>`），记 SKIPPED；该路径由 `ChatEvalTest` / `ChatAiIntegrationTest` 覆盖。
- 同 step3：坐席是临时演示员工，模拟访客用 203.0.113.x 来源 IP，管理员登录同邮箱 15 分钟 10 次，连跑要隔开。
