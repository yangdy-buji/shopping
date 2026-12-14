# shop-plugin-supply-manual — 人工供应商

| 项 | 值 |
|---|---|
| 包 code | `supply-manual` |
| 提供方 | `manual` |
| 契约 | `shop-spi-supply` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
没有 API 的供应商先用它上线：采购单出现在后台「供应链 → 人工采购单」，运营录入接单（供应商订单号、实付）或拒单、运单号与签收，平台按标准事件推进。包本身不访问任何外部系统、没有凭证、health 恒为 UP。以后该供应商有了 API，只需把连接的提供方换掉。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站自营直发身份 `dropship.self.vsmall.2c` 的 `supply.providers: [cj, manual]`，缺省连接 `manual-main`。中国站、B2B 站不绑定 |
| 连接 | `manual-main`、`manual-2`、`manual-3` 已在 `application.yml` 预登记（环境 LIVE，无凭证、无参数）；一个连接只能给一个供应商，用完再在配置里追加 `manual-4`… |
| 后台登记 | 在后台「供应链 → 供应商与连接」新建供应商并选一个未用的人工连接 |
| 功能开关 | **`supply.enabled`**（供应链总开关）+ **`supply.manual`**（人工录入操作；关闭时录入被拒，列表照常可看）；直发单要流到这里还需 `supply.handoff` 与 `supply.po.submit`。缺省全关 |
| 凭证 | 无 |

## 未启用或不可用时
包加载失败时采购单提交循环按包不可用退避（与其他货源包相同）；开关关闭时直发单停在待交接 / 待提交，录入操作被拒。

## 参考
- 实现细节与续传状态协议：[`CLAUDE.md`](CLAUDE.md)
