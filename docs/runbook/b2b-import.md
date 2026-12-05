# B2B 站点现有商品导入（一次性，可重跑）

设计：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §4.4；变更 b2b-#8、#9。脚本：`scripts/b2b/import_site_catalog.py`（只用标准库，自测 `python3 -I scripts/test_import_site_catalog.py`）。

## 准备
1. 站点目录：从站点仓库**导出**一份（不要在站点仓库里跑、不要改它）：`git -C ~/works/voyageseek archive 2db4ac9 PRODUCT_CATALOG.json assets/images/catalog/gallery | tar -x -C <临时目录>`。开工前先核对站点线上提交，数量应为 24 个商品、5 个类目、知识库 4 + 5 篇。
2. 环境变量（不接受命令行参数、不打印）：`B2B_IMPORT_BASE_URL`（管理后台地址）、`B2B_IMPORT_EMAIL`、`B2B_IMPORT_PASSWORD`、`B2B_IMPORT_TOTP_SECRET` 或一次性验证码 `B2B_IMPORT_TOTP`；自签名证书时 `B2B_IMPORT_CA_FILE`。账号需有 `b2b:publish` 与 `b2b:listing`（预置角色“B2B 主管”）；发布知识库另需 `b2b:kb`。后台员工登录是 `PASSPORT` 模式时（staging 已切换，变更 5-#785；脚本先查 `/api/admin/v1/auth/config`），本地 `/auth/login` 返回 404，两个导入脚本改经 `scripts/lib/passport_login.py` 登录：账号取账号文件 `PASSPORT_STAFF_FILE`（缺省 `~/.config/yuanyuan/staging-walk-staff.json`）里键为 `B2B_PASSPORT_ADMIN`（缺省 `admin`）的员工，这时不需要 `B2B_IMPORT_EMAIL` / `PASSWORD` / `TOTP`；规格表导入另需 `b2b:cost`。

## 步骤
1. 预演：`scripts/b2b/import_site_catalog.py --site-dir <临时目录> --dry-run`。不上传、不写库，报告商品 / 类目 / 知识库各会新建、更新、不变几个，以及待补清单。
2. 导入草稿：去掉 `--dry-run`。图片（商品图 1000 宽原图与站点类目图）按内容 sha256 去重（后台记了已传的，重跑不重复上传）。不要同时跑两份导入。
3. 处理待补清单（见下表），在后台补完。
4. 发布：后台逐个发布，或脚本加 `--publish`（只对**这次导入成功**——新建、更新、没变——且没有拦截类待补事项的商品与知识库文章调普通发布接口，不满足条件的照实报告、不强行发布）。站点发布另走“站点发布”页。

## 注意
- 上传失败（网络、5xx）自动重试 3 次；中途失败可能留下无人引用的图片对象，可以接受（重跑按内容 sha256 再传，旧对象不影响站点）。
- 导入记录只记“这个内容哈希已上传为这个对象键”，不去对象存储核对对象还在不在（那会把存储 IO 放进数据库事务）；对象被人为删掉后，站点发布会报 MEDIA_UNAVAILABLE，改文件内容或清掉导入记录即可重传。
- 第一次预演时图片还没上传，用的是占位对象键，所以已经导入过的商品在预演里可能显示“更新”；上传并真跑一次后，预演就与真跑一致（没变）。
- 管理员验证码每 30 秒一步、**每步只能用一次**：同一账号刚登录过（导入脚本、验收脚本、浏览器）再登录会 `AUTH_LOGIN_FAILED`，两次登录之间等 30 秒以上。给的是 `B2B_IMPORT_TOTP_SECRET` 时脚本会等到下一步自动重试一次；一次性验证码 `B2B_IMPORT_TOTP` 不重试。
- 地址不是 https 也不是本机时脚本会警告：管理员凭据与会话会明文传输。
- `--publish` 按待补事项的 **`code`**（不是 `field`）判断：类目上的提示（`BACKEND_CREATED`、`CATEGORY_NO_COVER`、`CATEGORY_BLOCKED`、`MANUAL_CATEGORY` 等，脚本里的 `NON_BLOCKING_CODES`）不拦，其余一律跳过并报告（没导入成功、后台改过、导入了但发布前须改、以及脚本不认识的新编码）。后台自己建的文章（这次没发过去的）不发布。“没变”的草稿会发布：有意留着不发的商品，先从站点清单去掉，或不要用 `--publish`。
- **`--overwrite-manual` 先不带它预演一遍**：带上之后人工改过的不再产生 `MANUAL_*` 待补项，预演看不出会覆盖哪些；商品也没有版本历史，覆盖了找不回来。先不带参数 `--dry-run` 看清 `MANUAL_LISTING` / `MANUAL_CATEGORY` / `MANUAL_KB` 清单，确认每一条都该以站点为准，再带上执行。

## 待补清单（`field`）
| field | 含义（每条另有稳定的 `code`，文案在 `B2B_IMPORT_TODO.<code>` 资源里，按请求语言返回） | 处理 |
|---|---|---|
| `specs` | 中英文规格行数不一致，或某行名称 / 取值缺一种语言 | 改站点的 PRODUCT_CATALOG.json 后重跑 |
| `slug` / `ref` / `title` | 页面名不合法（去掉 product- 与 .html 后须是小写字母数字连字符，≤ 80）、参考编号为空或 > 32、英文标题为空或过长，或与别的商品重复；`SLUG_RESERVED` = 页面名被站点旧跳转占用，页面打不开 | 同上 |
| `images` | 图片对象键不合法，或没有图片 | 补图后重跑 |
| `content` | 标题 / 简介 / 描述缺一种语言，或命中违禁词（已导入为草稿，发布前须改） | 后台改 |
| `backendCategory` | 在「B2B 贸易」下新建了后台叶子类目（无合规标记与税码）；`CATEGORY_NOT_BOUND` = 已有的展示类目没绑定叶子类目，新商品没导入 | 零售前补合规标记与税码；先在展示类目里绑定再重跑 |
| `category` | 类目缺字段、编号重复；`CATEGORY_BLOCKED` = 类目文字含违禁词，文字没导入（新类目及其下商品都跳过） | 改站点内容后重跑 |
| `manual` | 后台已人工改过，没有覆盖 | 确认站点内容应覆盖时加 `--overwrite-manual` 重导 |
| `kb` | 知识库文章命中违禁词、FAQ 条数中英文不一致 | 改站点内容后重跑 |
| `conflict` | 导入时别人同时改了这条 | 重跑 |
| `error` | 其他错误（日志里有堆栈，不含个人信息） | 看日志 |

## 重跑规则
内容没变的不写库（不升版本、不标待发布）；后台没动过且站点内容变了的更新（slug 沿用库里的）；后台人工改过的默认不覆盖。发布与下架不算人工改动。导入记录在表 `b2b_import_item`。

## 规格表（供货商 Excel）导入（b2b-#44）

设计 22 页 §4.5。脚本 `scripts/b2b/import_spec_sheet.py`（标准库 + macOS `sips` 做裁切与 gif 转 png；清单开了 `canvas` 时另需 Pillow，把展示图与款式图统一排到白底方图、按 `cover.images` 合成系列合影主图，b2b-#45；自测 `python3 -m unittest discover -s scripts -p 'test_import_spec_sheet.py'`），清单 `scripts/b2b/spec_sheet_cosmetics.json`（系列、款式与行、图片、英文文案、INCI 对照；图片与行的核对记录见 `docs/plans/b2b-cosmetics-import.md` 附录 A）。环境变量与登录同上；账号另需 **`b2b:cost`**（预置角色“B2B 主管”已有）。

1. 本地核对（不连后台）：`--specs-dir ~/works/specs --check --request-out ~/.cache/b2b-cosmetics-import/request.json --mapping-out ~/.cache/b2b-cosmetics-import/import-map.csv`。核对每个款式的行都在、每行恰好用一次、图片属于该行；加 `--images-out ~/.cache/b2b-cosmetics-import/shots` 把每个系列要上传的展示图（m 序号）与款式图（v 序号）写出来，上传前先看一遍是否整齐；请求 JSON **含底价**，只放本机缓存目录，不入库、不外发。对照表 CSV 不含价格。
2. 预演：`--specs-dir ~/works/specs --dry-run`（不上传、不写库，图片用占位 key）。
3. 导入草稿：去掉 `--dry-run`；只导部分系列用 `--only MB-01 --only SR-01`（不做“每行都被用到”的核对）。
4. 发布：后台逐个，或加 `--publish`（对本次涉及的草稿调普通发布接口，失败原因照实打印）；之后在“站点发布”页发布站点。
5. 校验：快照 `images[0]`、款式图 key 的 sha256 与对照表 `main_sha256` / `image_sha256` 一致；快照、构建产物、AI 知识里搜不到底价。

待补清单另有：`GTIN_MISSING`（条码无效或没有，按无条码导入，不拦发布）、`TRADE_MISSING`、`VARIANT_NAME_INVALID`、`FAMILY_NAME_INVALID`、`PRODUCTS_COUNT`、`PRODUCT_KEY_*`（该系列未导入，改清单重跑）、`MANUAL_TRADE`（底价后台改过，没覆盖；确认后 `--overwrite-manual`）。重跑会给已有系列补建新增的变体产品；已建的产品库产品不改（改名、改重量去产品库）。退出码：0 成功、1 接口错误、2 配置或清单错误。
