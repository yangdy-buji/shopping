# 生产数据初始化

依据：一期实施计划“迭代 4：生产环境与数据初始化（类目、商品、运费模板、税码、法律页面）”；迭代 4 用户决定 #1（与环境无关、先在 staging 做实）、#3（法律页面开关默认关闭）。

初始化包与脚本与环境无关：同一份数据、同一个脚本对 staging 与生产执行；数据经管理后台接口写入（走与运营相同的校验、审计与领域事件，搜索索引等下游自动更新），不直接写业务表。**不含任何密钥**。

## 内容

| 文件 | 内容 | 幂等键 | 写入方式 |
| --- | --- | --- | --- |
| `deploy/init/catalog.json` | 属性（8 个）、后台类目树（3 级，13 个类目、8 个叶子，税码与默认退货政策 30 天）、叶子类目属性模板、前台类目与绑定 | 属性 code；类目 / 前台类目 = 同一父节点下的名称 | 管理后台接口 |
| `deploy/init/fulfillment.json` | 平台配送运费模板 Standard shipping（与迁移种子一致）；首个自营仓（`draft`，待运营提供真实地址） | 模板名称；仓库 code | 管理后台接口 |
| `deploy/init/opening-inventory.json` | 期初库存（变更 iteration-4 #405）：各仓的 offer（offerId 或 sellerSku）、期初件数、单位成本；模板中的仓为 `draft`，待财务 / 运营按实盘填写 | 仓库（每仓只能录入一次，服务端拒绝第二次） | 管理后台接口 `POST /api/admin/v1/inventory/opening-balance`（需 `--opening-inventory`） |
| `deploy/init/config.sql` | 生产默认值：`tax.stripe` 关、`web.ga4.measurement-id` 空、`tax.fallback.enabled` true。`site.legal-pages`（迁移默认开，#140）与 `trade.pay-timeout`（迁移种子 PT15M，#326）不在这里写，脚本末尾打印实际值供核对 | 主键（INSERT IGNORE，不覆盖已有值） | MySQL 客户端 |

迁移已带的种子不在包内重复：业务、合规、风控运行参数（V202612225102，值等于代码默认）、承运商节假日（至 2027 年底；2028 年的须在 2027 年 Q4 补一个迁移）、运输时效、州基础税率、默认运费模板、通知模板、权限点与预置角色。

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

## 期初库存（上线前一次性，变更 iteration-4 #405）

上线前录入各仓期初库存的数量与单位成本，结算记 借 INVENTORY_ASSET 贷 OPENING_BALANCE_EQUITY（期初权益），之后采购入库、出库、退货、盘点、报损都自动记账（永续盘存，#403–#406）。

0. 权限：录入与查看都需要独立敏感权限 `inventory:opening-balance`（变更 iteration-5 #183，取代此前的 inventory:adjust）。迁移只授给预置角色财务；管理员（`*`）也可以。脚本 `--admin` 用的账号须持有该权限，只有 inventory:adjust 的库存运营会 403。
1. 财务 / 运营按实盘填写 `deploy/init/opening-inventory.json`（复制一份到安全位置填写亦可，用 `--opening-inventory <文件>` 指向它）：每仓一项，去掉 `draft`；每行 `offerId` 或 `sellerSku`（须唯一匹配）、`quantity`（加到可售的件数；已经在库的写 `0`）、`unitCost`（单位成本，含入库运费分摊，最多 4 位小数）。offer 第一次出现在期初里时，它**已在库的全部数量**一并计入期初：已有成本（此前用采购入库单录过）的按现有移动加权均价，没有成本的按本行单价。
   - 上线时已有的库存一律走期初，**不要用采购入库单补录**（会贷到应付采购款）。
   - 期初必须在切片 D2 上线后的第一笔采购入库之前完成；否则那笔入库会把旧在库量按新单价补记到存货盘盈盘亏；已经按新规则入过账的 offer 再进期初，其在库数量会被重复计入（系统无法区分切片 D2 前后的入库），账实核对 VALUATION 会报差异，需财务手工调账。
2. 预演：`scripts/ops/init-data.py --admin <地址> --opening-inventory <文件>`，核对每仓行数与合计金额（`[PLAN] 期初库存 WH1：N 行，合计 $…`）。
3. 写入：同一命令加 `--apply`。**每个仓只能录入一次**（requestId = `OPENING:{仓 id}`，再录 409 `INV_ADJUSTMENT_STATE`）；再次运行脚本时已录入的仓只比对（`[OK]` 或 `[DIFF]`），不重复提交。录错的部分用盘点（STOCKTAKE）调整，差额记 INVENTORY_GAIN_LOSS。
4. 核对：管理后台“库存 / 调整单”出现类型“期初库存”的已确认单；审计日志 `inventory:opening-balance`（含仓、行数、合计）；“报表 / 科目余额”INVENTORY_ASSET 借方 = OPENING_BALANCE_EQUITY 贷方 = 合计；次日库存每日对账（`report.inventory-recon`）的账实核对 VALUATION 无差异。
5. 财务月结时把 OPENING_BALANCE_EQUITY 转入留存收益或所有者权益（手工凭证，不在系统内）。

## 执行后核对

- 管理后台“商品 / 类目”：树与税码；“前台类目”：绑定。
- “发货设置 / 运费模板”：默认模板规则；“库存 / 仓库”：默认仓为真实仓库，`OAK1` 已停用或改为真实信息。
- “系统设置 / 参数与功能开关”：`site.legal-pages` 开（迁移默认，律师 review 见 docs/legal/review-checklist.md）、`trade.pay-timeout` PT15M、`tax.stripe` 按财务进度；脚本输出末尾打印了上线相关键的实际值。
- 首批商品由运营经管理后台或发品协议录入（不在初始化包内）。

## 本地验证（2026-11-02，临时 compose 项目 i4drill，空库 + 当前迁移）

预演 40 项 → `--apply` 创建 36 项（含 8 个属性、13 个类目、8 个模板、7 个前台类目；另有 4 项绑定）、config.sql 打印 5 个键 → 再次 `--apply` 创建 0 项、41 项 `[OK]`、差异 0（幂等）。运费模板与迁移种子比对一致；`WH1` 因 draft 跳过并提示 `OAK1` 占位仓。
