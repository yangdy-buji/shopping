# B2B 后台采购商（公司、联系人更正、邮箱更正、采纳差异）

运行号 530a28，开始 2026-11-25T13:40:04Z，站点 http://localhost:8788，后台 http://localhost:8001，Mailpit http://127.0.0.1:8025

| 步骤 | 结果 | 秒 | 说明 |
| --- | --- | --- | --- |
| preflight | PASS | 0.06 | 站点 localhost、后台、Mailpit 可达；角色 32 / 33 在；选品 enamel-pin-set、pastel-gift-box |
| flags | PASS | 0.12 | 关着时提交 404；b2b.inquiry 已打开；b2b.account 已打开，站点 /config 已反映（0s） |
| config | PASS | 0.04 | consentVersion=2026-11，上传 ≤10485760 字节 × 5 个，turnstileSiteKey=无，XSRF Cookie 已下发 |
| staff | PASS | 0.39 | 建 sales1、sales2（角色 32）与 lead（33）：随机口令、绑定 TOTP、改初始密码；结束时停用（--keep 保留） |
| setup | PASS | 0.33 | 买家 A（IQG5DD3WSIJ7R8，已验证）、买家 B（IQG5DD3WW9DQFA）；A 再匿名交一条姓名 / 电话不同的询盘 IQG5DD3X323SAT；商机 OPG5DD3X323SAR → sales1，OPG5DD3WW9DQF8 → sales2 |
| list | PASS | 0.02 | 主管按公司名查到 1 家（联系人 1、商机 2），无明文；sales1 看得到、sales2 看不到别人的公司但看得到自己的；mine=true 正常 |
| detail | PASS | 0.05 | 详情：联系人已验证、姓名邮箱掩码、两条询盘，差异 ['contactName', 'phone']；sales2 看详情 404；sales1 可编辑、可采纳 |
| company_edit | PASS | 0.06 | sales1 改名 / 市场 / 网站 / 规模备注成功（版本 0→1），旧版本再存冲突，ftp 与带账号网址被拒，sales2 改 404 |
| contact_correct | PASS | 0.05 | sales1 更正姓名、电话、语言（要理由；明文姓名已是新的，语言 zh，版本 1→2）；不填理由 400；sales2 更正 404 |
| adopt | PASS | 0.05 | sales1 采纳询盘 IQG5DD3X323SAT 的姓名：明文姓名变成询盘里的，姓名从差异里去掉（还剩 ['phone']）；别人采纳被拒、不填理由 400 |
| email_correct | PASS | 6.27 | 更正邮箱：无 lead 权限 / 别的业务员被拒、不填理由 400、改成别人的邮箱 409 B2B_EMAIL_TAKEN；成功后旧会话立即 401（新邮箱验证后仍 401），旧邮箱收到通知（不含新地址），新邮箱收到验证信，验证后能登录、看到历史询盘，联系人先回未验证；旧邮箱再要登录链接不发信 |
| audit | PASS | 0.04 | 审计 b2b:company:update、b2b:contact:update / email / adopt 共 8 条都有，且没有出现姓名、邮箱、公司名明文（只有字段名与理由） |
