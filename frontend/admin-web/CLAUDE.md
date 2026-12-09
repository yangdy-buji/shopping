# admin-web — 管理后台前端

React + Vite + Ant Design，按角色菜单（`src/menu.tsx`）；接口经 `@yuanyuan/api-client`，接口变更后 `npm run api:generate`。

## 约定
- 数据层：`src/queryClient.tsx` 的 `createAdminQueryClient`（main.tsx 与测试 `renderPage` 共用）；4xx 不重试。
- 查询失败：`QueryErrorNotifier` 全局提示（同一文案只一条；401 / 403、页面已卸载的不提示）。页面自己显示错误（`isError` / `error` 渲染 Alert、LoadError）的查询标 `meta: { silentError: true }`，避免重复；后台心跳类轮询同样标上（全局 review，变更 iteration-5 #859）。新写页面：列表失败不必自己处理也能被看到，要内联显示就加 meta。
- 提示文案用 `t("中文")`，键在 `src/locales/*.json`。
- 测试：`npm test`（vitest），`src/test-utils.tsx` 的 `serve` / `renderPage`。
