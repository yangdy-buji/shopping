# UAT 剧本（一期上线前）

用途：迭代 4 退出标准“UAT（运营、客服、财务各自走一遍日常流程）”。执行记录回填 `docs/launch/checklist-record.md` 的 E1。

| 剧本 | 执行人（预置角色） | 文件 |
| --- | --- | --- |
| 运营 | 自营运营、仓库、合规（隐私与同意）、管理员（员工与角色） | [operations.md](operations.md) |
| 客服 | 客服 | [customer-service.md](customer-service.md) |
| 财务 | 财务 ×2（双人复核需要两个账号） | [finance.md](finance.md) |
| 买家端冒烟 | 任一测试人员 | [buyer-smoke.md](buyer-smoke.md) |

## 公共前置条件

1. **环境与版本**：staging（买家站 9000、管理后台 9001、Mailpit 18025），版本 ≥ `8133168b`（含 PR #91–#94）。2026-11-03 时 staging 仍为 `fad8ff9`，须先由协调人发布（deploy-staging 工作流）。不在 dev 上做 UAT，dev 随每次合并重部署。
2. **账号**：每位执行人一个员工账号，首次登录绑定 TOTP；财务准备两个账号（下称“财务 A / 财务 B”），线下退款与对账差异处置都要两人。
3. **外部渠道是模拟服务**：Stripe 为 stripe-mock，EasyPost 为本地模拟，邮件进 Mailpit（不会发到真实邮箱）。没有 Stripe 测试 key 时买家站结算页不出现 Payment Element，**需要“已付款订单”的步骤用合成流量脚本造单**：协调人执行 `scripts/ops/synthetic-traffic.py --only order`（或在 GitHub 手动触发 staging-synthetic 工作流），记下输出的订单号。
4. **默认关闭的开关**：人机验证（Turnstile）关闭，页面不会出现挑战组件；渠道日对账定时任务 `payment.reconcile` 关闭，只能在后台手动对账；GA4 衡量 ID 为空。
5. **避开合成流量时段**：staging 每日 15:30 UTC 跑合成流量（约 10 分钟），运营剧本 2.1 会临时停用默认运费模板，避开该时段执行。
6. **已知缺口**：菜单“系统设置 / 参数与功能开关”点进去是 404（检查表 D1），UAT 不包含开关操作。

## 记录方式

- 每步勾选“通过”列（☐ → ☑），不通过时在“备注”写现象、截图文件名与时间（UTC）。
- 缺陷分级：P0 阻断上线（资金错误、数据泄露、主链路不可用）；P1 严重（功能错误且无替代操作）；P2 一般；P3 体验。P0 / P1 须修复后复测。
- 执行完成后填写剧本末尾的签字表。
