# B2B 站点现有商品导入（一次性，可重跑）

设计：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md` §4.4；变更 b2b-#8、#9。脚本：`scripts/b2b/import_site_catalog.py`（只用标准库，自测 `python3 -I scripts/test_import_site_catalog.py`）。

## 准备
1. 站点目录：从站点仓库**导出**一份（不要在站点仓库里跑、不要改它）：`git -C ~/works/voyageseek archive 2db4ac9 PRODUCT_CATALOG.json assets/images/catalog/gallery | tar -x -C <临时目录>`。开工前先核对站点线上提交，数量应为 24 个商品、5 个类目、知识库 4 + 5 篇。
2. 环境变量（不接受命令行参数、不打印）：`B2B_IMPORT_BASE_URL`（管理后台地址）、`B2B_IMPORT_EMAIL`、`B2B_IMPORT_PASSWORD`、`B2B_IMPORT_TOTP_SECRET` 或一次性验证码 `B2B_IMPORT_TOTP`；自签名证书时 `B2B_IMPORT_CA_FILE`。账号需有 `b2b:publish` 与 `b2b:listing`（预置角色“B2B 主管”）；发布知识库另需 `b2b:kb`。

## 步骤
1. 预演：`scripts/b2b/import_site_catalog.py --site-dir <临时目录> --dry-run`。不上传、不写库，报告商品 / 类目 / 知识库各会新建、更新、不变几个，以及待补清单。
2. 导入草稿：去掉 `--dry-run`。图片（商品图 1000 宽原图与站点类目图）按内容 sha256 去重（后台记了已传的，重跑不重复上传）。不要同时跑两份导入。
3. 处理待补清单（见下表），在后台补完。
4. 发布：后台逐个发布，或脚本加 `--publish`（对导入的商品与知识库文章调普通发布接口，不满足条件的照实报告、不强行发布）。站点发布另走“站点发布”页。

## 待补清单（`field`）
| field | 含义 | 处理 |
|---|---|---|
| `specs` | 中英文规格行数不一致，或某行名称 / 取值缺一种语言 | 改站点的 PRODUCT_CATALOG.json 后重跑 |
| `slug` / `ref` / `title` | 页面名不合法（去掉 product- 与 .html 后须是小写字母数字连字符，≤ 80）、参考编号为空或 > 32、英文标题为空或过长，或与别的商品重复 | 同上 |
| `images` | 图片对象键不合法，或没有图片 | 补图后重跑 |
| `content` | 标题 / 简介 / 描述缺一种语言，或命中违禁词（已导入为草稿，发布前须改） | 后台改 |
| `backendCategory` | 在「B2B 贸易」下新建了后台叶子类目（无合规标记与税码） | 零售前补合规标记与税码 |
| `manual` | 后台已人工改过，没有覆盖 | 确认站点内容应覆盖时加 `--overwrite-manual` 重导 |
| `kb` | 知识库文章命中违禁词、FAQ 条数中英文不一致 | 改站点内容后重跑 |
| `conflict` | 导入时别人同时改了这条 | 重跑 |
| `error` | 其他错误（日志里有堆栈，不含个人信息） | 看日志 |

## 重跑规则
内容没变的不写库（不升版本、不标待发布）；后台没动过且站点内容变了的更新（slug 沿用库里的）；后台人工改过的默认不覆盖。发布与下架不算人工改动。导入记录在表 `b2b_import_item`。
