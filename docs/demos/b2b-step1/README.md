# B2B 步 1（商品与发布）验收记录

**结论：2026-11-24 在 staging（vs）与预览站 `https://b2b.voyageseek.pages.dev` 上全部通过。** 生产站 `voyageseekllc.com` 没有改动（仍是止损后的静态站）。

| 项 | 值 |
| --- | --- |
| 平台 | staging `aa97c412`（feat/b2b-t13，后以 PR #177 合并，内容相同），开关 `b2b.site-publish` 打开 |
| 站点 | 仓库 `yangdy-buji/voyageseek` 分支 `b2b`，提交 `d47e43b` |
| 存储 | R2 桶 `voyageseek-site`，前缀 `staging/` |
| 脚本 | `scripts/b2b/import_site_catalog.py`、`scripts/demo/b2b/catalog_publish.py`（在 vs 上执行） |
| 报告 | [`run-1.md`](run-1.md)（8 步，第 8 步另跑）、[`run-1-backend-down.md`](run-1-backend-down.md) |

## 验收项

| 要求 | 结果 |
| --- | --- |
| 导入 24 个商品 | 24 商品、5 类目、知识库 9 篇全部导入并发布成功；待补 5 条（新建的后台类目零售前补合规标记与税码） |
| 首次发布 | 18:42:00 UTC 开始 → 18:50:09 记 LIVE（含首次推站点新代码的构建） |
| 改标题 ≤ 15 分钟 | 中英文页面 396 秒更新；还原 411 秒 |
| 下架 | 387 秒后中英文页面、类目页、站点地图都没有；重新发布 381 秒后回来 |
| 无改动手动发布 | SKIPPED，30 秒 |
| 回滚 | 77 秒回到上一版；改知识库草稿后自动发布记 SKIPPED，站点仍停在旧版；手动发布后回到最新 |
| 封禁 | 展示 0.1 秒内自动下架，页面 86 秒后撤下（强制发布不等防抖）；其他商品不受影响 |
| 停后端 | web、worker、gateway 停止后站点地图 70 个地址全部 200，抽样 5 页 49 张图片可加载；验完已恢复 |
| 旧地址 | master 站点地图 70 条全部 200 |
| 页面 | 首页（中英）、目录、商品页（1440 与 390 宽）截图核对，控制台无报错、无 4xx；预览带 `noindex` |
| 后台 | 展示商品、展示类目、知识库、站点发布四页在真实后端打开正常；编辑页见下「发现的问题」 |

## 发现的问题

- **http 域名访问后台时编辑页崩溃**（`crypto.randomUUID is not a function`）：非安全上下文没有这个函数，staging 用 `http://vs…:9001` 访问；https 与 localhost 不受影响。公用代码已有的问题，PR #178 修，复验通过。
- **编辑页在真实后端走查**（staging `1811fda8`，http 域名）：PR #178 后编辑页正常打开，真实图片预签名上传成功，AI 关闭时翻译提示「AI 起草暂不可用。」且表单不变，封禁商品的发布判定原因按中文逐条显示。走查另发现三处：已有图片没有缩略图、原生文件框外露、下架原因显示编码 `PRODUCT_BLOCKED`——同一 PR（feat/b2b-ui）修，在 dev 复验（结果见 `docs/handoff.md`）。
- **vs 解析不到内部 Maven 仓库**（2026-11-24 下午起）：vs 默认路由换到 192.168.12.x，原路由器 DNS（192.168.1.253）不通，Colima 的 DNS（192.168.5.1）查不到 `repo.yangdy.com`，镜像构建失败；Lima 的 192.168.5.2 仍能解析（读 `/etc/hosts`）。staging 停在 `1811fda8`。需要用户决定怎么修（见 handoff）。
- 管理员登录的验证码 30 秒内只能用一次：连续跑脚本第二次登录报 `AUTH_LOGIN_FAILED`。PR #178 让脚本等到下一个时间步重试一次。

## 没有验证的

- 生产切换（`master` 换 Astro、`voyageseek-site-prod` 桶、生产变量与 hook）：步 5，届时另问用户。
- AI 翻译草稿只对 claude-mock 通过，真实模型没跑。
- `deploy-prod.sh --profile b2b` 整条部署没跑过，等服务器。
- 产品库没有解封接口，封禁只对一次性演示商品做；staging 留下一个已封禁的演示产品与一条下架的展示（`demo-717864`）。
- Cloudflare 套餐额度没有权限查（按 Free 档设防：每月 500 次构建）。
