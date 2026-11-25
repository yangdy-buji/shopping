# B2B 步 2（询盘、账户、商机、报价）演示记录

**结论（2026-11-25，dev `d67231c`）：脚本 16 步第 1 轮 16 / 16 通过；浏览器走查（买家 1280 / 390、中英文，后台 1280 / 390）控制台、页面错误、请求失败均为 0；第 2 轮未能跑完，原因是 dev 的询盘风控限额（见「未完成」）。**

| 项 | 值 |
| --- | --- |
| 后端 | dev `shop-app:d67231c`（PR #184 合并后部署） |
| 站点 | 仓库 `voyageseek` 提交 `82c2881`，fixtures 快照构建，`wrangler pages dev`（4.164.0，经 Function 转发到 dev 后端） |
| 脚本 | `scripts/b2b/b2b_flows.py step2`、`scripts/b2b/run_local_site.sh`、`scripts/b2b/browser_walk.mjs`；离线自测 `scripts/test_b2b_flows.py` |
| 结果 | [`run-1.md`](run-1.md)（运行号 2e6a29）；浏览器走查 [`browser-walk.json`](browser-walk.json)；截图 `shots/`（PNG 调色板压缩，共约 1.3 MB） |

## 脚本验收（run-1）

16 步全过，明细见 [`run-1.md`](run-1.md)：开关、`/config`、上传（PDF / PNG / DOCX 正常，4 个伪装 400，10 MB + 9 字节 413）、询盘幂等（同键重放同号、换内容 422、缺键 / 坏键 / 未同意 400、并发只一条、honeypot 不落库不发信）、确认信登录（链接重放与乱令牌 400）、业务员隔离与联系方式留痕、报价（草稿 → PDF → 改价 → 发送 → 邮件 → 买家下载 PDF，文本含报价号、公司、品名、条款、合计；后端算 1,033.30）、合并、CSV 掩码与明文导出留痕、匿名化、断后端 502 JSON。

PDF 文本核对已对 dev 渲染的真实报价单验证（样张 `scripts/testdata/b2b-quote-sample.pdf`）。

## 浏览器走查

- 买家（`buyer-{en,zh}-{d,m}-*`）：产品页加清单 → 清单页 → 询盘表单带清单与附件提交成功（四种组合都创建了询盘，提交成功页截图因下面的限额问题和脚本改动没有保存）→ 确认信登录（`confirm-*`：打开邮件链接先出现“确认登录”页，点按钮才登录）→ 我的询盘与详情（商品 2 个）。
- 已有报价的买家（`quote-{en-d,zh-m}-*`）：登录链接 → 详情 → 下载报价 PDF（`QTG5C3M6FKFW1U-v1.pdf`，7179 字节，`%PDF`）。
- 断转发容器（`down-*`）：提交后出现“未能确认询盘已收到……可以重试，或改用邮件发送”与“重试 / 改用邮件发送”两个按钮（英文同）。
- 后台（`admin-{d,m}-*`）：商机列表、详情（时间线、联系人掩码、附件“未做病毒扫描”提示）、报价编辑抽屉、“预览 PDF”弹出新窗口（**未被拦**，请求 200 application/pdf）、分派规则。

## 产品问题（只记录，未改产品代码）

1. **询盘风控默认值对演示与真实办公室都偏紧。** `velocity.B2B_INQUIRY` 缺省 IP 10 分钟 5 条、24 小时 20 条；没有人机验证（dev 无 Turnstile）时超限直接 429，`retryAfterSeconds` 可达十几个小时（当天 UTC 零点）。一次完整 step2 约 10 次提交，所以连跑两轮会被挡；同一出口的多位买家（展会、办公室）也会被挡。生产有 Turnstile 时是 CHALLENGE 不是拒绝，影响小；请决定是否调默认值（演示时要在后台“风控”临时调高）。
2. **管理后台登录限流无 Retry-After。** 连续多次登录（脚本多轮 + 手工）后 429 `COMMON_RATE_LIMITED` 持续了十几分钟，响应里没有恢复时间。
3. **后台 390 宽度版式。** 侧栏固定占 80 px，顶栏与内容重叠，商机详情里的询盘标题、标签被截断（`admin-m-2-detail.png`）。后台本以桌面为主，请决定是否要求手机可用。
4. **站点询盘表单必填星号在桌面宽度单独占一行**（`buyer-en-d-3-form.png`：“Inquiry type”下面一行只有 `*`），观感上像漏字。
5. 后台商机详情里“未验证来源：提交时未登录”会显示在买家已点确认链接之后（设计上看的是提交当时是否登录，文案容易误读为“邮箱未验证”）。
6. （已处理，非产品问题）本地脚本三处问题：确认链接现在要点按钮、邮件检索要按时间排除旧信、`run_local_site.sh` 变量后紧跟全角标点。

## 未完成

- **第 2 轮（间隔超过限频窗口）没有跑完。** 第 1 轮与走查已用完 dev 的 24 小时 IP 限额（风控 `velocity.B2B_INQUIRY`，见问题 1），询盘提交被拒到 UTC 零点。我尝试把该阈值临时调高，被权限拒绝（属于风控配置变更），没有绕过。需要你决定：授权临时调高并在演示后改回，或等零点后重跑；脚本遇到长限频会直接失败并提示。
- 走查里四种组合的“提交成功页”截图缺失（同上，重跑可补）。
- 报告外：Safari / WebKit 没有走查；生产切换与 Turnstile 在步 5。

## 重跑

```
scripts/b2b/run_local_site.sh start            # 站点：SITE_DIR=/Users/admin/works/voyageseek-wt/demo
python3 -u scripts/b2b/b2b_flows.py step2 --report docs/demos/b2b-step2/run-2
node scripts/b2b/browser_walk.mjs --quoted-run <运行号> --out docs/demos/b2b-step2/shots
scripts/b2b/run_local_site.sh stop
```

**波 E 后回归（2026-11-25，dev `5e0729f`，站点 `eed7915`）：16 / 16 通过**（[`run-3.md`](run-3.md)；模拟买家改用 203.0.113.x 来源 IP；详见 [`../b2b-step4/README.md`](../b2b-step4/README.md) 末尾）。
