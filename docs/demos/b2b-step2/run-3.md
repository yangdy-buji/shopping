# B2B 步 2 演示（询盘、账户、商机、报价）

运行号 db6200，开始 2026-11-25T13:38:12Z，站点 http://localhost:8788，后台 http://localhost:8001，Mailpit http://127.0.0.1:8025

| 步骤 | 结果 | 秒 | 说明 |
| --- | --- | --- | --- |
| preflight | PASS | 0.03 | 站点 localhost、后台、Mailpit 可达；角色 32 / 33 在；选品 enamel-pin-set、pastel-gift-box |
| flags | PASS | 0.11 | 关着时提交 404；b2b.inquiry 已打开；b2b.account 已打开，站点 /config 已反映（0s） |
| config | PASS | 0.04 | consentVersion=2026-11，上传 ≤10485760 字节 × 5 个，turnstileSiteKey=无，XSRF Cookie 已下发 |
| uploads | PASS | 0.27 | PDF / PNG / DOCX 正常；4 个伪装文件 400 B2B_UPLOAD_TYPE；10485769 字节 413 B2B_UPLOAD_TOO_LARGE |
| inquiry | PASS | 0.22 | IQG5DCXWYVV4LH：同键重放同号（含换会话、换非内容字段）、换内容 422、缺键 / 坏键 / 未同意 400、用过的令牌 400；honeypot 回 IQG5DCXXATDO1U |
| double_click | PASS | 2.21 | 并发 [201, 409]，同一个号 IQG5DCXXH24J5Y，后台一条商机一条询盘 |
| confirm_login | PASS | 0.17 | 确认信含询盘号（商品行含标题）；consume → /me 邮箱与公司正确；我的询盘 RECEIVED，商品 2、附件 3；链接重放（两个浏览器）与乱令牌 400 B2B_LINK_INVALID，未登录 401（过期口径只验已用） |
| staff | PASS | 0.38 | 建 sales1、sales2（角色 32）与 lead（33）：随机口令、绑定 TOTP、改初始密码；结束时停用（--keep 保留） |
| backoffice | PASS | 0.28 | 商机 OPG5DCXWYVV4LF 状态 NEW 队列 SALES；honeypot 不落库不发信；转交 sales1；sales2 看不到（详情 404、列表空）；联系方式掩码；reveal 要理由并进审计；附件下载一致并进审计；备注、定跟进、推进 FOLLOWING，时间线齐 |
| quote | PASS | 0.23 | 报价 QTG5DCY36XR94Y：合计 958.30 → 改价 1033.30（后端算），第二份草稿 409，缺贸易术语发送 422，发送后锁定 409；商机 QUOTED；买家邮件到、买家看到报价并下载 PDF（7127 字节，%PDF），文本含报价号、公司、品名、贸易术语、合计，后台与买家两份文本一致 |
| other_buyer | PASS | 2.24 | 买家 C（IQG5DCY3QZFX1J）能看自己的；别人的询盘 404、别人的报价 PDF 404 |
| relogin | PASS | 14.23 | 退出 → 401；登录链接 → 邮件 → 登录；重放 400；冷却内不重复发；未登记邮箱同样 202 且不发信 |
| merge | PASS | 0.24 | IQG5DCYZHUZGG4、IQG5DCYZL4COP0 两条商机，中文确认信；主管合并 OPG5DCYZL4COOY → OPG5DCYZHUZGG2：默认列表只剩一条，includeMerged 两条，来源可追溯 |
| csv_export | PASS | 0.06 | CSV 只有掩码（无邮箱、姓名）；明文导出缺理由 400、有理由含邮箱并进审计；sales2 的导出不含别人的商机 |
| anonymize | PASS | 6.22 | 主管匿名化 2125584858975744003（业务员被拒）：会话 401、reveal 422、详情与 CSV 无明文、重复匿名化幂等、审计有记录、不再发登录链接 |
| backend_down | PASS | 0.45 | 断开 0s：/config → 502 B2B_API_UNAVAILABLE，提交 → 502，静态首页仍 200；转发容器恢复后 /config 200（邮件兜底在浏览器走查里看） |
