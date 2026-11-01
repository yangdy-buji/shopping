# 迭代 1：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的变更

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | 本地 S3 / SES 模拟 | 用 MinIO（S3）与 Mailpit（邮件收件箱）替代 LocalStack | 用户确认；LocalStack 新版镜像可能需要账号令牌，MinIO / Mailpit 免费开源无需账号 | 工程与交付规范 §4 local 环境 | 已回写 |
| 2 | 登录态 | 服务端会话（Spring Session + Redis、HttpOnly Cookie、CSRF 双提交）；买家滑动 30 天 / 绝对 90 天，员工空闲 30 分钟 / 绝对 12 小时；auth_refresh_token 改为设备登录记录 auth_session | 用户确认；API 与鉴权规范 §7、§8 与用户分页 JWT 方案冲突，一期无网关 | 用户、商家与权限“认证与数据隔离” | 已回写 |
| 3 | 员工账号 | 一期自营团队与平台运营都用 admin_account（邮箱 + Argon2id + 强制 TOTP，首次登录绑定），商家视角接口固定 seller_id = 1；seller_staff 留给二期商家端；SSO 二期 | 用户确认；API 与鉴权规范 §8 | 用户、商家与权限“认证与数据隔离” | 已回写 |
