# 生产数据初始化

依据：一期实施计划“迭代 4：生产环境与数据初始化（类目、商品、运费模板、税码、法律页面）”；迭代 4 用户决定 #1（与环境无关、先在 staging 做实）、#3（法律页面开关默认关闭）。

初始化包与脚本与环境无关：同一份数据、同一个脚本对 staging 与生产执行；数据经管理后台接口写入（走与运营相同的校验、审计与领域事件，搜索索引等下游自动更新），不直接写业务表。**不含任何密钥**。

## 内容

| 文件 | 内容 | 幂等键 | 写入方式 |
| --- | --- | --- | --- |
| `deploy/init/catalog.json` | 属性（8 个）、后台类目树（3 级，13 个类目、8 个叶子，税码与默认退货政策 30 天）、叶子类目属性模板、前台类目与绑定 | 属性 code；类目 / 前台类目 = 同一父节点下的名称 | 管理后台接口 |
| `deploy/init/fulfillment.json` | 平台配送运费模板 Standard shipping（与迁移种子一致）；首个自营仓（`draft`，待运营提供真实地址） | 模板名称；仓库 code | 管理后台接口 |
| `deploy/init/config.sql` | 生产默认值：`tax.stripe` 关、`site.legal-pages` 关（法律页面，律师审阅后开启）、`web.ga4.measurement-id` 空、`trade.pay-timeout` PT15M、`tax.fallback.enabled` true | 主键（INSERT IGNORE，不覆盖已有值） | MySQL 客户端 |

迁移已带的种子不在包内重复：承运商节假日（至 2027 年底；2028 年的须在 2027 年 Q4 补一个迁移）、运输时效、州基础税率、默认运费模板、通知模板、权限点与预置角色。

**待业务确认（外部条件）**：类目树与属性是首批上线的起步结构，运营确认首批商品后替换；税码一律 `txcd_99999999`（General – Tangible Goods），专用税码由财务按 Stripe Tax 税码表与各州登记情况确认；运费价格沿用迁移种子（Standard $5.99 起、Expedited $14.99 起），运营确认；首个自营仓的地址、电话、截单时间由运营提供。迁移种子里的 `OAK1`（Oakland）是开发用占位仓，生产上线前改为真实默认仓或停用。

## 执行

前提：目标环境已部署（迁移完成），初始管理员已首次登录并绑定 TOTP。

```bash
# 1. 预演（默认，不写入）：列出将创建的项与已存在但不一致的项
scripts/ops/init-data.py --admin https://admin.example.com

# 2. 写入：只建缺失项（已存在的保留，差异只报告）
scripts/ops/init-data.py --admin https://admin.example.com --apply

# 3. 运行参数与功能开关（二选一）
scripts/ops/init-data.py --admin http://localhost:9001 --apply --config-sql-container shop-staging-mysql-1   # compose 部署
mysql -h <rds-endpoint> -u <admin> shop < deploy/init/config.sql                                               # 生产：DBA 经堡垒机 / SSM 执行
```

- 凭据：密码 `INIT_ADMIN_PASSWORD`（缺省交互输入）、TOTP 验证码 `INIT_ADMIN_TOTP`（缺省交互输入）；不写入仓库与日志。
- `--update`：把已存在但与包不一致的类目税码、运费模板规则、前台类目绑定改成包内值（变更运营维护过的数据，执行前先预演确认）。
- 已有属性模板的类目不覆盖（运营维护过），只报告差异。
- 每次写入都记审计日志（操作人 = 登录的员工）。

## 执行后核对

- 管理后台“商品 / 类目”：树与税码；“前台类目”：绑定。
- “发货设置 / 运费模板”：默认模板规则；“库存 / 仓库”：默认仓为真实仓库，`OAK1` 已停用或改为真实信息。
- “系统设置 / 参数与功能开关”：`site.legal-pages` 关、`tax.stripe` 按财务进度；脚本输出末尾打印了上线相关键的实际值。
- 首批商品由运营经管理后台或发品协议录入（不在初始化包内）。

## 本地验证（2026-11-02，临时 compose 项目 i4drill，空库 + 当前迁移）

预演 40 项 → `--apply` 创建 36 项（含 8 个属性、13 个类目、8 个模板、7 个前台类目；另有 4 项绑定）、config.sql 打印 5 个键 → 再次 `--apply` 创建 0 项、41 项 `[OK]`、差异 0（幂等）。运费模板与迁移种子比对一致；`WH1` 因 draft 跳过并提示 `OAK1` 占位仓。
