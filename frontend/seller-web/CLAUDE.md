# seller-web — 商家后台前端

React + Vite + Ant Design，手机和电脑都要能用（入驻商家多半在手机上处理发货和售后）。接口经 `@yuanyuan/api-client/seller`，只调用 `/api/seller`。

## 约定
- 商家身份只来自登录会话：页面不传、也不显示可改的商家 id；接口返回 404 就按“找不到”处理，不提示是别家的数据。
- 菜单、按钮按会话里的权限码显示（`src/session.ts`、`src/SellerLayout.tsx`）；前端隐藏只是体验，后端照样校验。
- 登录会话带站点信息（币种、语言、国家、业务时区）。时间一律用 `src/siteTime.ts`，地址表单按站点切换（`src/ui/Address.tsx`：中国站选区划，美国站填州与邮编）。
- 文案用 `t("中文")`，中英两份在 `src/locales/`，`src/i18n/locales.test.ts` 守护两边齐全。
- 异步按钮、弹窗从 `src/ui/async` 引入，返回 Promise 即自动加载、防连点。筛选与页码放地址栏（`src/ui/useUrlState`）；个人信息不进地址。
- 查询失败由 `src/queryClient.tsx` 统一提示。
- 不向商家显示的内容：买家邮箱、平台内部备注、其他商家的报价与扣点。
- 测试：`npm test`（vitest），`src/test-utils.tsx`；按钮名用正则匹配（antd 会在两个汉字间插空格，加载图标也会进名字）。
- 本机开发：`npm run dev`（5174，`SELLER_API_PROXY` 指向后端）。

## 部署
静态文件打进 admin-web 镜像，由同一个 nginx 在 8081 提供（`nginx.conf`、`../admin-web/Dockerfile`），安全响应头与管理后台共用。入口是 `seller.{base}` 或端口 8003（`docs/runbook/domains.md`）。
