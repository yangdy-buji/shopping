# S5 / S3c CJ 接入包 dev 演示（`c8b6b61`，2026-11-20）

命令：`python3 -u scripts/demo/platform-spi/supply_cj.py --fast-label --totp-file ~/.config/yuanyuan/dev-admin-totp`（总控在临时 worktree 执行；缺省 TOTP 路径是仓库内相对路径，临时 worktree 里没有，须显式指定）。CJ 侧为本机 cj-mock，待 CJ 沙箱账号到位后复演。

## 核对表

| 场景 | 核对项 | 期望 | 实际 | 结果 |
| --- | --- | --- | --- | --- |
| S5 | cj-mock 健康 | True | True | ✅ |
| S5 | 参数 supply.po.max-overrun 为缺省值（不临时调大） | 0.05 | 0.05 | ✅ |
| S5 | 目录搜索命中 cj-mock 商品 | CJP-MUG-002 | CJP-MUG-002 | ✅ |
| S5 | 绑定（虚拟仓 = 供应商虚拟仓） | 2123735941107118081 | 2123735941107118081 | ✅ |
| S5 | cj-mock 库存 webhook 推送到网关 | 200 | 200 | ✅ |
| S5 | 虚拟仓可售 = 60 − 安全水位 6 | 54 | 54 | ✅ |
| S5 | 子单数（同仓不拆单） | 1 | 1 | ✅ |
| S5 | 付款 webhook（自签 payment_intent.succeeded） | 200 PUBLISHED | 200 PUBLISHED | ✅ |
| S5 | 付款后订单状态 | WAIT_SHIP | WAIT_SHIP | ✅ |
| S5 | 子单业务身份 | dropship.self.vsmall.2c | dropship.self.vsmall.2c | ✅ |
| S5 | 子单发货仓 = 供应商虚拟仓 | 2123735941107118081 | 2123735941107118081 | ✅ |
| S5 | 采购单提供方 / 状态 | cj ACCEPTED | cj ACCEPTED | ✅ |
| S5 | 调用轨迹：四步 → 待付款 → 付款 → 受理 | True | True | ✅ |
| S5 | cj-mock 收到的 createOrderV3（同一单号） | 1 | 1 | ✅ |
| S5 | 先预询运费（QUOTE:OK） | True | True | ✅ |
| S5 | 预期总额 = 货款 + 预询运费 | 10.48 | 10.48 | ✅ |
| S5 | 可接受上限含运费上限 | True | 上限 11.79（运费上限 5.28） | ✅ |
| S5 | 没有 PRICE_ABOVE_MAX 工单 | 0 | 0 | ✅ |
| S5 | webhook 推送到网关（ORDER、LOGISTIC） | 200 200 | 200 200 | ✅ |
| S5 | 采购单状态 | SHIPPED | SHIPPED | ✅ |
| S5 | 订单状态 | SHIPPED | SHIPPED | ✅ |
| S5 | 买家追踪信息含运单号 | True | True | ✅ |

结论：全部通过（共 22 项）
