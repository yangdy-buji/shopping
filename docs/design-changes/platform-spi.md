# 平台 SPI、业务身份与新子系统：设计变更与实现细化

计划见 `docs/plans/platform-spi-master.md`。编号段：A 业务身份 #1–#99、R 运行时 #200–#299、S 供应链 #300–#399、K 分析 #400–#499、N 与 AI #500–#599、X 选品 #600–#699、G 引流 #700–#799、M 渠道迁移 #800–#899。
表格列：| # | 主题 | 内容 | 理由 | 设计出处 | 状态 |（状态写“待回写”，回写后改“已回写（日期）”；需要用户确认的在状态后加“请用户确认”。）

| # | 主题 | 内容 | 理由 | 设计出处 | 状态 |
|---|---|---|---|---|---|
| 110 | 短链站点 go.{base}（C1） | `derive_domains` 增加 `SHOP_HOST_GO`（缺省 `go.<后缀>`）与 `PUBLIC_GO_URL`；网关新增 go 虚拟主机：根路径 4–10 位字母数字短码（只允许 GET / HEAD）改写到后端 `/go/{短码}`，每 IP 限流区 `shop_go`（`GATEWAY_GO_RATE` / `GATEWAY_GO_BURST`，缺省 10r/s、20，超限 429），不转发 Cookie、隐藏后端 Set-Cookie；`/bio`、`/bio/*` 与 `/_next/static/`、`/_next/image` → buyer-web；其余 404。旧端口 8000 增加 `/go/` → 后端（同一限流区），供 dev / staging 在不开域名方式时验证。渲染脚本把 `SHOP_HOST_GO` 列为域名方式必填；`compose.yaml` 网关环境、`deploy-prod.sh` 证书主机名核对、`gen-local-certs.sh` hosts 行同步。测试：`scripts/test_deploy_domains.py`（`SHOP_HOST_GO == go.vsmall.cc`）、`scripts/test_gateway_routes.py` `GoShortLinkSiteTest`、`scripts/ops/gateway-domain-check.sh`（A / B / E / D 节新增 go 检查） | 评审页 B3：短链域名没有站点、请求到不了应用。与设计的差异：①后端路径设计未写，定为 `/go/{code}`（K1 按此实现，已写进 K1 任务卡）；②`/bio` 是 Next.js 页面，只放行 `/bio` 时静态资源会 404，所以放行 `/_next/static/`、`/_next/image`（只读）；③任务卡改动范围外改了 `compose.yaml`（网关拿不到 `SHOP_HOST_GO` 会拒绝启动）、`render-gateway.sh`、`deploy-prod.sh`、`test_gateway_routes.py`（HOSTS 夹具），均为同一网关配置的必要连带；④`PUBLIC_GO_URL` 只推导，后端暂不读取，K1 生成短链时接入 | 引流页「来源归因」短链域名；评审页 B3；计划 C1 | docs/design/ 已同步（2026-11-16），主文档待回写 |
