# admin-web — 管理后台前端

React + Vite + Ant Design，按角色菜单（`src/menu.tsx`）；接口经 `@yuanyuan/api-client`，接口变更后 `npm run api:generate`。

## 约定
- 数据层：`src/queryClient.tsx` 的 `createAdminQueryClient`（main.tsx 与测试 `renderPage` 共用）；4xx 不重试。
- 查询失败：`QueryErrorNotifier` 全局提示（同一文案只一条；401 / 403、页面已卸载的不提示）。页面自己显示错误（`isError` / `error` 渲染 Alert、LoadError）的查询标 `meta: { silentError: true }`，避免重复；后台心跳类轮询同样标上（全局 review，变更 iteration-5 #859）。新写页面：列表失败不必自己处理也能被看到，要内联显示就加 meta。
- 提交加载态：异步的提交按钮 / 弹窗确定 / 表单提交，从 `src/ui/async` 引入 `Button` / `Modal` / `Form`（同名替换 antd 的），处理函数返回 Promise 即自动加载、防连点；onClick 要把 Promise 返回出去（不写 `void`，mutation 用 `mutateAsync`）。守护 `src/ui/asyncGuard.test.ts`（全部页面受检查；变更 iteration-5 #861、#862）。
- 提示文案用 `t("中文")`，键在 `src/locales/*.json`。
- 二次确认：不可撤销或影响资金、在售状态的操作（退款复核、下架、重试开票等）先确认再提交，正文写明后果；行内操作用 `Popconfirm`，其余用 `modal.confirm`（外部 review 2026-12-19）。
- 长表单的抽屉 / 弹窗：`src/ui/useCloseGuard`，`Form onValuesChange` 置脏，`onClose` / `onCancel` 走保护，保存成功后清脏；短表单不用接。
- 列表筛选、页码、打开的详情放地址栏：`src/ui/useUrlState`（replace 回写，空值与缺省值不进地址）；个人信息（邮箱、电话等）不进地址。
- 时间显示一律按站点业务日时区：`formatSiteTime(value)`（`src/siteTime.ts`，组件里也可用 `site.ts` 的 `useSiteTime()`），不要再直接写 `toLocaleString`；测试要指定时区时在会话桩里给 `siteBusinessZone` 或调 `setCurrentBusinessZone`。
- 测试：`npm test`（vitest），`src/test-utils.tsx` 的 `serve` / `renderPage`。
