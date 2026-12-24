# 生产数据初始化

依据：一期实施计划“迭代 4：生产环境与数据初始化（类目、商品、运费模板、税码、法律页面）”；迭代 4 用户决定 #1（与环境无关、先在 staging 做实）、#3（法律页面开关默认关闭）。

初始化包与脚本与环境无关：同一份数据、同一个脚本对 staging 与生产执行；数据经管理后台接口写入（走与运营相同的校验、审计与领域事件，搜索索引等下游自动更新），不直接写业务表。**不含任何密钥**。

## 内容

| 文件 | 内容 | 幂等键 | 写入方式 |
| --- | --- | --- | --- |
| `deploy/init/catalog.json` | 属性（8 个）、后台类目树（3 级，13 个类目、8 个叶子，税码与默认退货政策 30 天）、叶子类目属性模板、前台类目与绑定 | 属性 code；类目 / 前台类目 = 同一父节点下的名称 | 管理后台接口 |
| `deploy/init/fulfillment.json` | 平台配送运费模板 Standard shipping（官网口径：Standard $5.95、Expedited $14.95 全美统一，与迁移种子 + V202612226601 一致）；首个自营仓（`draft`，待运营提供真实地址） | 模板名称；仓库 code | 管理后台接口 |
| `deploy/init/promotion.json` | 营销活动：全店满 $75 免 Standard 运费（FREE_SHIPPING，长期有效，出资方 SELLER，变更 iteration-5 #662） | 活动 type + 名称（requestId 固定）；已存在不覆盖，只报告差异；草稿 / 暂停时上线 | 管理后台接口 |
| `deploy/init/opening-inventory.json` | 期初库存（变更 iteration-4 #405）：各仓的 offer（offerId 或 sellerSku）、期初件数、单位成本；模板中的仓为 `draft`，待财务 / 运营按实盘填写 | 仓库（每仓只能录入一次，服务端拒绝第二次） | 管理后台接口 `POST /api/admin/v1/inventory/opening-balance`（需 `--opening-inventory`） |
| `deploy/init/config.sql` | 生产默认值：`tax.stripe` 关、`web.ga4.measurement-id` 空、`tax.fallback.enabled` true；上线即开的 6 个开关 `payment.reconcile`、`analytics.shortlink`、`analytics.attribution`、`analytics.survey`、`agent.assets`、`agent.content-guard`（只改迁移建的、从未动过的行，即 version = 0）。`site.legal-pages`（迁移默认开，#140）与 `trade.pay-timeout`（迁移种子 PT15M，#326）不在这里写，脚本末尾打印实际值供核对 | 主键（INSERT IGNORE，不覆盖已有值） | MySQL 客户端 |

迁移已带的种子不在包内重复：业务、合规、风控运行参数（V202612225102，值等于代码默认）、承运商节假日（至 2027 年底；2028 年的须在 2027 年 Q4 补一个迁移）、运输时效、州基础税率、默认运费模板、通知模板、权限点与预置角色。

**待业务确认（外部条件）**：类目树与属性是首批上线的起步结构，运营确认首批商品后替换；税码一律 `txcd_99999999`（General – Tangible Goods），专用税码由财务按 Stripe Tax 税码表与各州登记情况确认；运费按官网口径（Standard $5.95、满 $75 免运费、Expedited $14.95；用户 2026-11-10 确认），AK / HI / PR 加价与不配送规则官网未提及、保留待用户决定（iteration-5 #661）；首个自营仓的地址、电话、截单时间由运营提供。迁移种子里的 `OAK1`（Oakland）是开发用占位仓，生产上线前改为真实默认仓或停用。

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
- `--only catalog,freight,warehouses,promotions`：只执行其中几部分（缺省全部）；期初库存与 config.sql 仍按各自参数。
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

## 演示数据（VS Mall 官网商品，只用于 dev / staging，变更 iteration-5 #670–#676）

`scripts/ops/seed-demo-catalog.py` 经管理后台接口幂等写入官网 12 件有图商品，给买家站改版与演示用。**不是**初始化包的一部分，生产上拒绝执行（`--env` 只收 dev / staging，管理后台主机只允许回环地址或带 dev / staging 子域标签的域名，其余退出码 2）。

写入内容：品牌 VS Mall；后台类目 Apparel（Tops & Tees / Knitwear / Bottoms / Accessories）、Home & Living（Pillows & Throws / Bath / Candles & Scents / Kitchen & Table），叶子税码 `txcd_99999999`、默认退货 30 天（与初始化包一致）；规格属性 color / size（缺失时新建，缺的可选值只追加）；12 件商品（名称、价格、描述取官网，官网货号作 sellerSku；Pointelle Knit Cardigan 颜色 × 尺码 6 个规格、Cotton Crew Tee 4 个尺码，其余单规格，规格货号如 `VS-AP-004-GRE-S`），图片 `{slug}-1200.webp` 经商品图片上传接口真实传到 MinIO；offer 内容审核通过、设标准价、默认仓 INBOUND 入库（默认每个 50 件，**演示用；生产的首批库存走期初库存**）、上架；前台类目同名两棵树（图标用对应商品图）并绑定；首页楼层 PRODUCT_LIST “New arrivals”（服饰 8 件）、“The home edit”（家居 4 件）并发布。

幂等：按货号 sellerSku 判重，已存在的 offer 按状态只补缺的步骤（审核、定价、可售为 0 时入库、草稿上架）；入库单 requestId 固定（`vsmall-demo:inbound:{offerId}`），服务端去重，重跑不会重复入库；类目、前台类目按同一父节点下的名称，楼层按标题，已存在的跳过；**不下架、不修改**其他商品，已绑定其他类目的前台类目不覆盖，被手动下架或封禁的演示商品不重新上架。

```bash
# 1. 预演（登录后只读比对，不写入、不上传）
scripts/ops/seed-demo-catalog.py --dry-run                                   # dev：http://localhost:8001
scripts/ops/seed-demo-catalog.py --env staging --admin http://localhost:9001 --dry-run

# 2. 写入
scripts/ops/seed-demo-catalog.py
scripts/ops/seed-demo-catalog.py --images ~/works/voyageseek/assets/images/products --stock 30
```

- 凭据（不打印、不入库）：密码 `SEED_ADMIN_PASSWORD`，缺省读 `~/.config/yuanyuan/{env}.secrets` 的 `BOOTSTRAP_ADMIN_PASSWORD`（首次登录改过密码的以环境变量为准）；TOTP 密钥 `--totp-file`（缺省 `~/.config/yuanyuan/{env}-admin-totp`）或 `SEED_ADMIN_TOTP_SECRET`，也可直接给一次性码 `SEED_ADMIN_TOTP`；邮箱 `SEED_ADMIN_EMAIL`，缺省 secrets 的 `BOOTSTRAP_ADMIN_EMAIL`。管理员未绑定 TOTP 时失败，不替人绑定。
- 域名方式访问（自签名证书）时加 `--ca-file`。
- 满 $75 包邮活动不在本脚本里：用 `scripts/ops/init-data.py --admin http://localhost:8001 --only promotions`（预演）→ 加 `--apply` 建并上线（`deploy/init/promotion.json`）。`--only` 让 dev 只建活动，不顺带建初始化包的类目与前台类目（会出现在买家站导航）。凭据 `INIT_ADMIN_PASSWORD`、`INIT_ADMIN_TOTP_SECRET`（dev 密钥在 `~/.config/yuanyuan/dev-admin-totp`）。预演出现 `[WARN] 另有生效中的 FREE_SHIPPING 活动` 时（如此前演示留下的低门槛包邮），报价取对买家更优者，按需在营销中心结束。
- 图片为官网“同类商品示意图”（Representative photo），上线前须确认授权或换实拍。
- 自测：`python3 -m unittest discover -s scripts -p test_seed_demo_catalog.py`（守卫、规格展开、幂等判定、数据与官网一致）。
