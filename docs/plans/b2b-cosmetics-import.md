# B2B 化妆品规格表导入方案

## 0. 用户决定（2026-12-04）
1. 官网：现在就把 voyageseekllc.com 切到平台快照，后端先用 vs 上的 staging（生产构建读 staging 快照，询盘 / 聊天经 Tunnel 走 staging；以后买正式服务器再迁）。切换前需要：正式 Turnstile key、推站点 master、Pages 生产变量与 deploy hook——Cloudflare 与推 master 每步先问。
2. 类目：新建展示类目「Cosmetics / 化妆品」放全部系列，「美妆与个护」不变。
3. 粒度：一个系列一个展示商品，颜色 / 香型 / 容量为页内“可选款式”。
4. 底价：新权限点 `b2b:cost`，预置给「B2B 主管」；业务员报价低于底价只提示、不显示数值。

> 2026-12-04。输入：`~/works/specs/Specification form -Manuka Bee&Sregluar&Lumitrail.xlsx`（下称“规格表”）与 `~/works/specs/三款切图/`。
> 图片与行的对应表、带中文品名的缩略图对照：`~/.cache/b2b-cosmetics-import/image-row-map.csv`、`contact-1..3.jpg`。

## 1. 现状

### 1.1 规格表
| 工作表 | 品牌 | 行数（SKU） | 系列 | 说明 |
|---|---|---|---|---|
| Manuka Bee | 小蜜坊 | 43（第 12–54 行） | 15 | 唇部护理、护手霜、身体霜；英文品名有，描述只有中文 |
| Sregular | 丝律 | 10（第 9–18 行） | 6 | 洗发水 500/320 ml、发膜、头皮精华；**没有条码**，多数尺寸为 “/” |
| Lumitrail | 绽绮 | 12（第 9–20 行） | 3 | 慕斯唇霜、流光唇露、双头唇釉；**只有中文品名**，12 行共用 3 张图 |

- 列：品名、描述、成分（INCI，最长 600+ 字）、图片、EXW 价（USD）、起订量（全是 5K）、单品尺寸 / 净重 / 容量 / EAN-13 / 包装类型、中包（数量、ITF-14、毛重、尺寸）、外箱（数量、ITF-14、毛重、尺寸）、托盘（全是 “/”）、保质期（3 年）。表头的供应商名、原产国、港口为空，交货条件 EXW、币种 USD。
- 条码：55 个 EAN-13 唯一；**第 40、41 行只有 12 位**（缺一位，不编造，进待补清单）；Sregular 无条码。
- 第 42–43 行与 15–16 行、44–46 行与 31–33 行**不是重复**：条码、价格、装箱都不同（另一版本 / 不含盲盒包装），按独立 SKU 导入。
- 图片：表内图片是浮动图，部分锚点落在上一行，已按“与哪一行纵向重叠最多”重算，并用包装上的文字（青提茉莉 / MELLOW MUSK / apple / guava 等）抽查，全部 65 行都有图；其中一部分是系列合照（护手霜三色、儿童唇膏三款等）或黑底图，不适合做首图。
- 切图：3 个文件夹各 13 张 790 宽的**详情长图**（印尼版英文，含 BPOM / Halal 页），只覆盖 3 个系列：
  - `Lip Balm` → 亲蜜润唇棒（第 12–14 行）
  - `honey glow lip Balm`（文件名“防晒沁润美唇棒”）→ **蜜光变色唇膏（第 20–21 行）**，不是第 25 行的缎光防晒唇膏（看图核对：同一水晶管）
  - `lip essence` → 嘟嘟变色唇部精华（第 15–16 行，可能也适用 42–43），格式是 gif

### 1.2 系统
- B2B：展示类目、展示商品（双语）、产品库（款 + 产品）、快照发布（R2 + Pages 构建）都已有；导入接口只认旧站 `PRODUCT_CATALOG.json` 格式。
- **官网 voyageseekllc.com 仍是旧静态站**（第 5 步正式上线未开始，11-26 用户选择暂不切到 staging）；接平台快照的是预览站 `b2b.voyageseek.pages.dev`（staging）。只导入、发布不会让官网出现这些商品。
- 现有类目 5 个，最接近的是 `beauty`「Beauty & personal care / 美妆与个护」（4 个商品），没有“化妆品”类目；站点类目只有一层。

## 2. 短板与补齐

| # | 短板 | 补齐 |
|---|---|---|
| G1 | 「同时建产品」一个展示商品只建 1 个产品，规格表是一个系列多个颜色 / 香型 / 容量 | 导入时一次建款 + 多个变体产品（变体属性：颜色 / 香型 / 规格），EAN-13 作 GTIN；展示商品关联全部变体 |
| G2 | 站点商品页没有“可选款式”，变体的名称、图片无处展示 | 快照加 `variants`（双语名称、条码、首图），站点商品页加“可选款式”区块（需改站点仓库与快照契约，版本兼容） |
| G3 | 规格每格 ≤160 字，成分表放不下 | 展示内容加双语 `ingredients` 长文字段（≤4000），站点折叠显示“成分 / Ingredients” |
| G4 | 图片 1–8 张、只收 jpg/png/webp，没有详情长图 | 加 `detailImages`（最多 20 张，按顺序），站点商品页底部纵向展示；gif 先检查是否动图，静态的转 png |
| G5 | **底价无处存放**（展示商品设计上不含价格，供应链模块按零售 offer 绑定，不适用） | b2b 新表 `b2b_product_trade`（按产品，不按展示商品）：EXW 单价 + 币种、交货条件、起订量、中包 / 外箱 / 托盘原始数据、来源（表名 + 行号）。后台展示商品详情加“内部贸易信息”；报价单行低于底价时提示。快照、AI 知识、web-b2b 接口一律不带，加测试断言 |
| G6 | 没有 Excel 规格表导入 | `scripts/b2b/import_spec_sheet.py` 解析 xlsx（含图片锚点重算、WPS 单元格图片）→ 新接口 `POST /api/admin/v1/b2b/import/spec-sheet`（`dryRun`，按条码，无条码按 表名+行号 幂等，写草稿），复用 `b2b_import_item` 的哈希与“人工改过不覆盖” |
| G7 | 包装与物流数据 | 单品净重 → 产品库重量（库里英制，`Units` 换算）；中包 / 外箱 → 展示内容“包装”（公开，如 “24 pcs / inner box · 192 pcs / carton · 59.6×43.6×32.6 cm · 8 kg”）；保质期、容量 → 规格；起订量 5K → `moqQty` 5000 |

## 3. 字段去向

| 规格表 | 去向 | 公开 |
|---|---|---|
| 品名（英 / 中） | 系列名 → 展示商品标题；颜色 / 香型 → 变体名；产品标题 | 是 |
| 描述（中） | 短描述、描述、亮点（中文原文 + 英文译文，标“需人工确认”） | 是 |
| 成分 | `ingredients` | 是 |
| 图片 / 切图 | 首图 + 图集（≤8）/ 变体图 / 详情长图 | 是 |
| EXW 价、币种、交货条件 | `b2b_product_trade` | **否** |
| 起订量 | `moqQty` 5000 + `b2b_product_trade.moq` | 是 |
| 尺寸、净重、容量、包装类型 | 规格 + 产品库重量 / 净含量 | 是 |
| EAN-13 | 产品 GTIN、变体条码 | 是（批发采购常用） |
| 中包 / 外箱（数量、ITF-14、毛重、尺寸） | 展示内容“包装” + `b2b_product_trade` 原始值 | 数量与尺寸公开，ITF-14 只存内部 |
| 保质期 | 规格 | 是 |
| 供应商名、原产国、港口（本表为空） | `b2b_product_trade` | 否（“supplier / 供应商”在禁词表里） |

缺失或无效的值（Sregular 条码与尺寸、第 40–41 行条码、托盘、Lumitrail 英文名）不编造，写进导入报告的待补清单。

## 4. 实施步骤

1. 代码（一个 PR，分层门禁）：G1–G7 后端、迁移、后台页、导入脚本；站点仓库另一个 PR（快照契约加可选字段 `variants`、`ingredients`、`detailImages`，旧快照照常构建）。
2. 文案：中译英由我起草，系列名与变体名对照表随 PR 给你审；功效宣称按美国市场收敛（见 §5）。
3. dev：`dryRun` 看报告 → 导入 → 逐条校验（下面 §6）。
4. staging：导入、发布，在预览站 `b2b.voyageseek.pages.dev` 中英文逐页校验。
5. 官网：按你的决定（见问题 1）。

### 4.1 展示整齐化（2026-12-05，b2b-#45）

上站后目录与详情页参差不齐（图片大小、比例、留白不一）。处理：清单开 `canvas`，全部展示图与款式图排到 1200 白底方图；13 个多款系列用 `cover.images` 合成合影主图；包装行按组合并；站点侧目录按品牌分组、详情长图折叠；staging 下架四个示意款。上传前用 `--check --images-out` 看图。

## 5. 合规提示（美国市场）

- 防晒唇膏 SPF20 / SPF35（第 20–21、25 行）在美国属 OTC 药品宣称；“防脱 / 去屑 / 炎症”（Sregular）同样是药品宣称；“抗皱、淡纹”只能写外观改善。英文文案改为外观与保湿描述，原中文宣称不上站，单列给你决定。
- 儿童唇膏含盲盒毛绒零钱包（第 22–24 行）：儿童产品另有 CPSIA 要求，文案不写“适合 3–12 岁儿童”的安全承诺。
- 切图里的 BPOM / Halal 是印尼注册与认证，不是美国认证；保留图片，但文字不引用为认证。

### 5.1 实施中的处理与待你审（2026-12-05）
| # | 事项 | 现在的处理 | 需要你 |
|---|---|---|---|
| C1 | 第 25 行品名“缎光防晒唇膏”，主图包装印 SPF35 | 系列 MB-06 改名 “Satin Moisturizing Lipstick / 缎光滋润唇膏”，文案不提防晒；主图仍是带 SPF35 的包装 | 换无 SPF 字样的图，或不上这个系列 |
| C2 | Sregular 320 ml 瓶身印 “Anti-dandruff” / “Preventing hair loss” | 英文名改 “Clarifying” / “Hair Strengthening”，文案不写去屑、防脱 | 确认图片可接受，或换图 |
| C3 | 详情长图里有 “Anti-Wrinkle”、“100% approve” 等字样，以及印尼 BPOM / Halal 页 | 蜜光唇膏的两张 SPF 详情图与空白页已略过；其余照用，文字不引用为认证 | 逐张过一遍详情图，指出要删的 |
| C4 | 儿童产品（MB-05 果园礼盒、MB-10 动物、MB-12 棒棒糖） | 不写适用年龄与安全承诺 | 上架前确认 CPSIA 资料 |
| C5 | Pentawards 获奖宣称 | 没写 | 有证书可加 |
| C6 | MB-15 包装印 “Mist Veil Recovery Body Lotion”，表里品名 “Twilight Glow Recovery Body Cream” | 标题按表 | 确认以哪个为准 |
| C7 | 护手霜 / 身体霜成分是中文，按 INCI 对照表（清单 `inciZh`）译成英文 | 已译 | 请懂 INCI 的人核对 |
| C8 | Lumitrail 只有中文品名，英文系列名与色名是我起草的 | 已用 | 审英文名 |
| C9 | 第 40、41 行条码 12 位、Sregular 无条码 | 按无条码导入（待补 `GTIN_MISSING`），站点不显示条码 | 供货商补条码后在产品库补 |

## 6. 校验

- 每个已发布商品：快照里 `images[0].key` 的 sha256 = 对照表里该行源图（转码后）的 sha256；变体图同理；标题、条码、起订量与源行一致。
- 预览站中英文每页截图，与源图、规格表品名拼成对照页，人工逐张看一遍。
- 在快照 JSON、构建产物 HTML、AI 知识文本里搜价格（1.3 / 2.07 / EXW 等），应为 0 处。
- 聊天知识 token 水位（成分表加进来后）低于 60,000。

## 附录 A. 图片与行的对照（2026-12-05 核对）

依据：表内图片按“与哪一行纵向重叠最多”重算锚点（WPS 单元格图片按 DISPIMG 编号），再放大包装上的文字逐张核对（颜色、香型、容量、品名）。组合图按像素横向裁出单款（`[x0,x1]`，`sips` 起点 0 会被当成未设而居中裁，脚本把起点钳到 ≥1，8 张裁图逐张看过）。切图目录只用于详情长图。全部抽出的行图与裁图在 `~/.cache/b2b-cosmetics-import/rows/`、`crops/`（`crops-check.jpg` 为裁图拼版），运行时的 sha256 对照见 `import-map.csv`。

| 系列 | 标题（中） | 款式：行 → 图 | 首图 | 详情长图 |
|---|---|---|---|---|
| MB-01 | 小蜜坊亲蜜润唇棒 | 蜂蜜：MB r12 → image1.png；葡萄：MB r13 → image2.jpeg；水蜜桃：MB r14 → image3.jpeg | MB r12 image1.png | `Lip Balm`（略过 小蜜坊亲蜜润唇棒03-印尼-1_13.png） |
| MB-02 | 小蜜坊嘟嘟丰俏变色唇部精华 | 粉色：MB r15 → image5.jpeg；橙色：MB r16 → image4.jpeg；甜心蜜桃（钥匙扣版）：MB r42 → image35.png 裁 [212,1398]；落日蜜橘（钥匙扣版）：MB r43 → image35.png 裁 [1529,2715] | MB r15 image7.png | `lip essence` |
| MB-03 | 小蜜坊棒棒糖护手霜 | 茶香蜜柑：MB r17 → image9.png；桂香浅秋：MB r18 → image10.png；松木宇宙：MB r19 → image11.png | MB r17 image9.png | — |
| MB-04 | 小蜜坊蜜光变色唇膏 | 粉色：MB r20 → image13.png；橙色：MB r21 → image12.png | MB r20 image13.png | `honey glow lip Balm`（略过 61f10d96640f855bcac21a77b4bcc07f.jpg, c24e182f8cc05d78adbba92cbf3413ce.jpg, 防晒沁润美唇棒印尼版_13.png） |
| MB-05 | 小蜜坊缤纷果园儿童润唇膏礼盒 | 榴芒甜心：MB r22 → image14.png；荔枝冰酿：MB r23 → image16.png；芝士椰椰：MB r24 → image15.png | MB r22 image14.png | — |
| MB-06 | 小蜜坊缎光倍润唇膏 | 4 克：MB r25 → image18.png | MB r25 image18.png | — |
| MB-07 | 小蜜坊麦卢卡蜂蜜高保湿特润唇膏 | 4 克：MB r26 → image20.jpeg | MB r26 image20.jpeg | — |
| MB-08 | 小蜜坊蜂蜜角鲨烷修护特润唇膏 | 4 克：MB r27 → image21.jpeg | MB r27 image21.jpeg | — |
| MB-09 | 小蜜坊高保湿抚纹唇膜 | 青提茉莉：MB r28 → image23.png；桃桃奶皮：MB r29 → image24.png；杨枝甘露：MB r30 → image25.png | MB r28 image23.png | — |
| MB-10 | 小蜜坊动物乐园儿童润唇膏 | 蓝莓奶昔（盲盒礼盒）：MB r31 → image28.png；桉叶柠檬（盲盒礼盒）：MB r32 → image29.png；竹林蜜果（盲盒礼盒）：MB r33 → image27.png；蓝莓奶昔（单支吸塑卡）：MB r44 → image38.png 裁 [1142,2221]；桉叶柠檬（单支吸塑卡）：MB r45 → image38.png 裁 [2306,3386]；竹林蜜果（单支吸塑卡）：MB r46 → image38.png 裁 [0,1077] | MB r31 image28.png | — |
| MB-11 | 小蜜坊花蜜菁萃精油润唇膏 | 栀子花：MB r34 → image33.png；桂花：MB r35 → image31.png；玫瑰：MB r36 → image32.jpeg | MB r34 image33.png | — |
| MB-12 | 小蜜坊儿童倍护润唇棒 | 无香：MB r37 → image34.png 裁 [573,1671]；葡萄：MB r38 → image34.png 裁 [1667,2767]；水蜜桃：MB r39 → image34.png 裁 [2769,3866] | MB r37 image34.png | — |
| MB-13 | 小蜜坊五合一保湿美唇棒 | 粉色：MB r40 → image36.png；橙色：MB r41 → image37.png | MB r40 image36.png | — |
| MB-14 | 小蜜坊岚韵紧致护手油霜 | 忍冬蜜语：MB r47 → image39.png；晨露白桃：MB r48 → image40.png；暮林之境：MB r49 → image41.png；雾栖苹果：MB r50 → image42.png；浅沁芭乐：MB r51 → image43.png | MB r47 image39.png | — |
| MB-15 | 小蜜坊浅醺修护身体油霜 | 温麝归宁：MB r52 → image44.png；柔情蜜意：MB r53 → image45.png；晚曳浅缠：MB r54 → image46.png | MB r52 image44.png | — |
| SR-01 | 丝律控油强韧平衡洗发水 | 500 ml：SR r9 → image49.png；320 ml：SR r17 → image54.png | SR r9 image49.png | — |
| SR-02 | 丝律控油蓬松空气感洗发水 | 500 ml：SR r10 → image48.png；320 ml：SR r15 → image55.png | SR r10 image48.png | — |
| SR-03 | 丝律控油净澈洗发水 | 500 ml：SR r11 → image47.png；320 ml：SR r16 → image53.png | SR r11 image47.png | — |
| SR-04 | 丝律强韧固发洗发水 | 500 ml：SR r12 → image50.png；320 ml：SR r18 → image56.png | SR r12 image50.png | — |
| SR-05 | 丝律三重角蛋白高光修护发膜 | 238 g：SR r13 → image51.png | SR r13 image51.png | — |
| SR-06 | 丝律头皮平衡赋活精华液 | 99 ml：SR r14 → image52.png | SR r14 image52.png | — |
| LT-01 | 绽绮爱的奏鸣曲慕斯唇霜 | U01 自我悦纳：LT r9（无单款图）；U02 亲蜜共振：LT r10（无单款图）；U03 炽热共生：LT r11（无单款图）；U04 本真回归：LT r12（无单款图） | LT r9 image57.png | — |
| LT-02 | 绽绮爱的奏鸣曲流光唇露 | M01 橘络心跳：LT r13（无单款图）；M02 耳际粉温：LT r14（无单款图） | LT r13 image58.png | — |
| LT-03 | 绽绮双生能量双头不沾杯唇釉 | L01 裸岩：LT r15（无单款图）；L02 雾愈：LT r16（无单款图）；L03 晶玫：LT r17（无单款图）；L04 炽珀：LT r18（无单款图）；L05 莓夜：LT r19（无单款图）；L06 赤珀：LT r20（无单款图） | LT r15 image59.png | — |
