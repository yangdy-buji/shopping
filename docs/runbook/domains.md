# 域名与证书

依据：用户确认的域名规划（2026-11-02）：基础域名可配置；默认值 2026-11-14 由 `voyageseekllc.com` 改为 `vsmall.cc`（用户决定，平台所有子域随之切换；告警、客服等邮箱地址不变）；DNS 在 Cloudflare；本机用 SwitchHosts + 自签证书验证；预发与线上以后再配正式证书。设计：买家端前端架构 §1（同域转发、admin 独立域名）、总纲“开放平台域名 open.vsmall.cc”、通知与统计“发信域配置 SPF / DKIM / DMARC”。设计变更 iteration-4 #170–#179。

> **2026-12-17 生产基础域名改为 `vsgoods.com`**（用户在 Cloudflare 注册，作为美国站 To C 主域名；对应 handoff A3）：`deploy/env/prod.env`、`prod-b2b.env` 的 `SHOP_BASE_DOMAIN=vsgoods.com`，买家站字标缺省值与页脚版权行随之改为 vsgoods.com（中国站仍由 `site.brand.wordmark` 配置为 vsshop.cn）。dev / staging 与本机验证仍用 `vsmall.cc`（`hooks-dev.vsmall.cc`、`*-staging.vsmall.cc` 等不变），下文示例里的 `vsmall.cc` 在生产一律读作 `vsgoods.com`。
>
> 生产主机就绪后按第 5、6 节对 `vsgoods.com` 做一遍：DNS 记录、Full (strict)、Origin CA 证书（`vsgoods.com, *.vsgoods.com`）、Stripe / PayPal / EasyPost live webhook 指向 `https://hooks.vsgoods.com/...`、Google OAuth 回调加 `https://www.vsgoods.com/api/buyer/v1/auth/google/callback`。发信域名用户已配好（2026-12-17）。
> 旧域名跳转：只给 `vsmall.cc` 与 `www.vsmall.cc` 加 Cloudflare Redirect Rule（301 到 `https://www.vsgoods.com` + 原路径与查询串）；**不要整域跳转**，`hooks-dev`、`*-staging`、`b2b-api-staging` 等 dev / staging 主机名仍在用。

## 1. 域名表

`{base}` = `SHOP_BASE_DOMAIN`（默认 `vsmall.cc`）。staging 加环境子域：`www.staging.{base}` 等（`SHOP_ENV_SUBDOMAIN=staging`）；dev 保持 localhost 端口方式，域名方式可选（`www.dev.{base}` 等）。

| 主机名 | 内容 | 网关转发 | 其余路径 |
| --- | --- | --- | --- |
| `www.{base}` | 买家站 | `/api/buyer/*` → 后端 web；`/healthz` → 后端就绪探针；其余 → buyer-web | `/api/*`（非 buyer）、`/webhooks/*`、`/open/*`、`/skills/*`、`/v3/*`、`/.well-known/agent-skills.json`、`/llms.txt` 一律 404 |
| `{base}`（裸域） | — | 301 → `https://www.{base}` + 原路径与查询串 | — |
| `admin.{base}` | 管理后台 | `/api/admin/*`（含客服工具侧栏 `/api/admin/v1/cs/tool-sidebar/*`）→ 后端 web；其余 → admin-web | `/api/*`（非 admin）、`/webhooks/*`、`/open/*`、`/skills/*`、`/v3/*` 404 |
| `seller.{base}` | 商家后台（#1066） | `/api/seller/*` → 后端 web；其余 → 商家后台静态文件（打在 admin-web 镜像里，端口 8081） | 其余 `/api/*`、`/webhooks/*`、`/open/*`、`/skills/*`、`/v3/*` 404；路径护栏 |
| `open.{base}` | 开放平台 | `/open/*`（发品协议；MCP 上线后同在 `/open/` 下）、`/skills/*`、`/.well-known/agent-skills.json`、`/llms.txt`、`/v3/api-docs/open` → 后端 web（前四类按 IP 限流，超限 429） | 其余 404（含 `/v3/api-docs` 汇总与 buyer / admin 分组） |
| `hooks.{base}` | 外部回调 | `/webhooks/*`（Stripe、EasyPost、客服工具）→ 后端 web | 其余 404 |
| `static.{base}` | 公开商品图与素材库图片 | `GET / HEAD /product/*`、`/assets/*`（G1b，platform-spi #732）→ MinIO `/{桶}/product/*`、`/{桶}/assets/*`（不转发 Cookie / Authorization，缓存 1 天）；`/img/{240\|480\|960\|1600}/{product\|assets}/….webp` → 小图（cn-#135，第 4 节） | 私有前缀（`aftersale/` 等）与其他路径 404，写方法 403 |
| `media.{base}` | 预签名直传与签名读取 | `/{桶}/*` 且带 SigV4 查询签名（`X-Amz-Signature`）或 CORS 预检 → MinIO，原样透传 Host 与 URI（签名包含 Host） | 无签名 403，桶外路径 404 |
| `ops.{base}` | Grafana | → lgtm:3000（WebSocket） | 来源不在 `GATEWAY_OPS_ALLOW` 时 403；**不在公网 DNS 发布** |
| `b2b-api.{base}` | B2B 官网接口（设计 22 §10；Cloudflare 边缘 / Tunnel 回源） | `/api/b2b/*` → 后端 web（只在本主机把 `X-Edge-Key`、`X-Edge-Client-IP` 转给后端，由 `EdgeKeyFilter` 校验；其他主机与旧端口一律清空这两个头）；`/api/b2b/v1/chat/sessions/{id}/events`（聊天事件流 SSE）关闭缓冲、读超时 900s；`/healthz` → 后端就绪探针；请求体上限 12m | 其余 404（含 `/api/buyer`、`/api/admin`、`/webhooks/*`）。后台主机 `/api/admin/v1/chat/sessions/{id}/events` 同样关闭缓冲、900s；其他主机与旧端口 8000 / 8001 的 `/api/b2b/*` 404 |
| `go.{base}` | 短链与 link-in-bio（平台 SPI C1，设计变更 platform-spi #110） | 根路径下 4–10 位字母数字的短码（如 `/9QxT`，只允许 GET / HEAD）改写为后端 `/go/{短码}`（短链跳转接口，计划任务 K1；K1 合并前后端返回 404），按 IP 限流（`GATEWAY_GO_RATE` / `GATEWAY_GO_BURST`，超限 429），不转发 Cookie、隐藏后端 `Set-Cookie`；`/bio`、`/bio/*` 及其静态资源 `/_next/static/*`、`/_next/image` → buyer-web | 其余 404（含 `/api/*`、`/webhooks/*`、后端路径 `/go/*` 本身） |

未知 Host（含直接用 IP 访问）不回落到任何站点：TLS 时握手拒绝（`ssl_reject_handshake`），明文 80 返回 444（断开）。

`media.{base}` 是用户规划之外新增的（#171，请用户确认）：浏览器直传商品图 / 售后凭证与售后凭证的短时签名 GET 需要一个浏览器可达、且与签名 Host 一致的对象存储地址；用户要求私有前缀不经 `static`，所以单独一个只放行带签名请求、不缓存的主机名。迁 AWS 后预签名直接指向 S3 区域端点，`media` 可下线。

## 2. 配置项

推导只在 `scripts/lib/deploy-common.sh` 的 `derive_domains` 一处实现；部署脚本（`deploy-dev-local.sh`、`deploy-prod.sh`）与 `rollback-drill.sh` 在读取 env 与 secrets 之后调用。**已设置的值一律保留**，所以任何一项都可以单独覆盖。

| 配置项 | 缺省 | 说明 |
| --- | --- | --- |
| `SHOP_DOMAIN_MODE` | `0`（prod.env 为 `1`） | `1` 开启域名方式；`0` 时什么都不推导，dev / staging 与之前完全相同 |
| `SHOP_BASE_DOMAIN` | `vsmall.cc` | 基础域名（小写；末尾的点会去掉） |
| `SHOP_ENV_SUBDOMAIN` | 空（staging.env `staging`、dev.env `dev`） | 环境子域 |
| `SHOP_HOST_WWW` / `APEX` / `ADMIN` / `SELLER` / `OPEN` / `HOOKS` / `STATIC` / `MEDIA` / `OPS` / `GO` / `B2B_API` | `www.{后缀}`、`{后缀}`、`admin.{后缀}`、`seller.{后缀}`…、`go.{后缀}`、`b2b-api.{后缀}` | 逐项覆盖主机名（后缀 = `[环境子域.]{base}`） |
| `SHOP_PUBLIC_SCHEME` | `https` | 浏览器看到的协议（Cloudflare 或网关 TLS）；本机不配证书试验时 `http` |
| `SHOP_PUBLIC_PORT` | 空（staging.env `9443`、dev.env `8443`） | 浏览器看到的端口；443 / 80 自动省略 |
| `GATEWAY_LEGACY_PORTS` | `1`（prod.env `0`，预检强制） | 旧端口方式 8000 / 8001（不看 Host、全部路径都在）。dev / staging 必须保留：部署冒烟、easypost-mock 轨迹回调（`http://gateway:8000/webhooks/…`）与演示脚本依赖它 |
| `GATEWAY_DOMAIN_BIND` | `127.0.0.1`（prod.env `0.0.0.0`） | 域名端口的绑定地址 |
| `GATEWAY_HTTP_PORT` / `GATEWAY_HTTPS_PORT` | `80` / `443`（staging.env `9080` / `9443`，dev.env `8088` / `8443`） | 宿主机端口（`deploy/compose.domains.yaml`） |
| `GATEWAY_TLS_DIR` | 空（prod.env `/etc/shop/tls`） | 仓库外的证书目录，内含 `fullchain.pem` + `privkey.pem`；设置后网关监听 443、80 只做 301 跳转 |
| `GATEWAY_TLS_OFFLOAD` | 空 | prod 不给证书目录时须设 `1`，表示 TLS 在网关前的代理 / 负载均衡终止（此时域名端口应绑 127.0.0.1） |
| `GATEWAY_OPS_ALLOW` | `127.0.0.1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16` | ops 主机允许的来源（逗号分隔） |
| `GATEWAY_OPEN_RATE` / `GATEWAY_OPEN_BURST` | `10r/s` / `20` | 开放接口（`/open/*`、`/skills/*`、`/.well-known/agent-skills.json`、`/llms.txt`）按来源 IP 限流，旧端口与域名方式共用一个区，超限 429；Webhook 不限流（review 跟进 D #203） |
| `GATEWAY_GO_RATE` / `GATEWAY_GO_BURST` | `10r/s` / `20` | 短链跳转（`go.{base}` 的短码与旧端口 8000 的 `/go/`）按来源 IP 限流，超限 429（平台 SPI C1）；`/bio` 不限 |
| `GATEWAY_BROWSE_RATE` / `GATEWAY_BROWSE_BURST`、`GATEWAY_TRADE_RATE` / `GATEWAY_TRADE_BURST`、`GATEWAY_BUSY_RETRY_AFTER` | `100r/s` / `200`、`200r/s` / `400`、`10` | 防洪：买家站浏览桶与交易桶（全站合计，`www` 与旧端口 8000 共用），超限 429 + `Retry-After`（平台 SPI C2，见 [prod-docker.md](prod-docker.md)“防洪”） |
| `GATEWAY_REALIP_FROM` | `127.0.0.1`（prod.env 为 Docker 网桥 + Cloudflare 网段） | 网关只信任这些上游的 X-Forwarded-For（逗号分隔，渲染脚本逐个生成 `set_real_ip_from`） |

推导出的值与使用方：

| 推导值 | 缺省（prod） | 使用方 |
| --- | --- | --- |
| `PUBLIC_BUYER_URL` | `https://www.{base}` | 后端 `BUYER_BASE_URL`（`shop.buyer.base-url`：订单 / 发货 / 客服邮件链接、会话撤销链接、隐私请求回执、OIDC 回调 `{url}/api/buyer/v1/auth/{google\|apple}/callback`、拒付证据里的退货政策链接）；buyer-web `SITE_URL`（canonical、结构化数据） |
| `PUBLIC_ADMIN_URL` | `https://admin.{base}` | 后端 `ADMIN_BASE_URL`（运营邮件里的后台链接） |
| `PUBLIC_SELLER_URL` | `https://seller.{base}` | 后端 `SELLER_BASE_URL`（商家邀请邮件里的开通链接） |
| `PUBLIC_OPEN_URL` | `https://open.{base}` | 后端 `OPEN_PUBLIC_BASE_URL`（`shop.open.public-base-url`：技能包、`agent-skills.json`、`llms.txt` 里的地址；为空时取请求根地址） |
| `PUBLIC_HOOKS_URL` | `https://hooks.{base}` | 在 Stripe / EasyPost / 客服工具侧登记回调地址（第 6 节）；另以 `SUPPLY_WEBHOOK_BASE_URL` 传给后端（`shop.supply.webhook-base-url`），供应链 `supply.webhook-health` 重新登记回调时拼 `{url}/webhooks/supply/{provider}/{connection}`，为空（端口方式）时只开工单不登记（S3，platform-spi #344） |
| `PUBLIC_GO_URL` | `https://go.{base}` | 短链的对外地址（`{url}/{短码}`）。compose 以 `ANALYTICS_GO_BASE_URL` 传给后端（`shop.analytics.go-base-url`），后台短链列表据此显示对外链接；为空（端口方式）时显示买家站 `/go/{短码}`（K1，platform-spi #402） |
| `S3_PUBLIC_BASE_URL` | `https://static.{base}` | 后端对象存储 `public-base-url`：商品图公开地址 = `{static}/product/…` |
| `IMAGE_VARIANT_BASES` | 同 `S3_PUBLIC_BASE_URL` | 买家站可以取小图的图片地址前缀，空格分隔（cn-#135）；须经网关提供。端口方式缺省为空，页面用原图 |
| `S3_PUBLIC_ENDPOINT` | `https://media.{base}` | 后端对象存储 `public-endpoint`：预签名 PUT / GET 的地址 |
| `GRAFANA_ROOT_URL` | `https://ops.{base}` | Grafana `GF_SERVER_ROOT_URL`（告警邮件里的链接） |
| `MAIL_FROM` | `VoyageSeek <system@{base}>` | 业务邮件发件人（staging 同样用基础域名：SES 只验证一个发信域） |
| `CSP_IMG_SRC` / `CSP_CONNECT_SRC` | static / media 源 | buyer-web 结算与支付页严格 CSP 的 `img-src`；admin-web 的 `img-src` 与 `connect-src`（商品图显示与预签名直传）。未开启域名方式时 compose 缺省为本机 MinIO 端口 |

不推导的：`STRIPE_RETURN_URL`（`shop.channel.stripe.return-url`，已接到环境变量、缺省空）。回跳页 `/checkout/result` 需要父单号，全局固定地址会落到“Order not found”；一期只有卡与钱包、不发生跳转，接入跳转类支付方式时改为按单生成回跳地址（#174）。

**已存的图片地址不随基础域名变化**：管理后台上传图片后回填的是完整的公开地址（含主机名），切换基础域名或从 localhost 切到域名后，已有商品图仍指向旧地址。上线前在生产环境录入数据即可；若需迁移，按前缀批量替换商品图 URL（#176）。

## 3. Cookie 与 CORS

- **Cookie 一律 host-only**（不带 `Domain` 属性）：会话 `SHOP_SID`（买家）/ `SHOP_ADMIN_SID`（员工）/ `SHOP_SELLER_SID`（商家员工）、`XSRF-TOKEN`、游客购物车与设备 Cookie 都只回到设置它的主机，`www` 与 `admin` 等子域互不共享，与主流电商一致（Amazon、Shopify 后台与店面分域、会话不共享）。代码中没有任何 `setDomain` / `Domain=`；`AccountFlowIntegrationTest` 断言买家登录与员工登录的 `Set-Cookie` 均不含 `Domain`。生产 `SECURE_COOKIES=true`（预检强制），`SameSite=Lax`、`HttpOnly`。
- **GA4**：gtag 缺省 `cookie_domain: auto` 会把 `_ga` 写到 `.{base}`，随请求带到 admin / open / hooks。买家站改为 `cookie_domain: "none"`（只写在 `www.{base}`）。
- **CORS**：两个站点的接口都与页面同源（`/api/buyer` 在 www、`/api/admin` 在 admin、`/api/seller` 在 seller），后端不配置 CORS，也不应新增；开放接口给服务端 Agent 调用，不需要浏览器跨域。唯一的跨源请求是浏览器向 `media.{base}` 直传 / 读取对象，由 MinIO（迁 AWS 后为 S3 桶的 CORS 规则）应答预检，网关放行无签名的 `OPTIONS`。

## 4. 网关

配置由 `deploy/docker/nginx/render-gateway.sh`（挂成 `/docker-entrypoint.d/40-shop-gateway.sh`）在容器启动时拼装：`templates/gateway.conf.template`（公共部分）+ `legacy.conf.template`（`GATEWAY_LEGACY_PORTS=1`）+ `domains.conf.template`（`GATEWAY_DOMAINS=1`）+ `domains-tls.conf.template`（`GATEWAY_TLS=1`）。主机名、网段、端口在渲染前校验，不合法（主机名重复、网段含非法字符、开启 TLS 但缺证书等）时网关拒绝启动、不生成半套配置。部署脚本在模板有改动时重建网关（生产每次都重建），模板改动随部署生效；只换证书时要手工重建网关（见 §5）。

- 旧端口方式渲染结果与改动前逐行相同（去掉注释后 `nginx -T` 对比，只多一个 WebSocket 用的 `map`）；dev / staging 的 `docker compose config` 除网关挂载方式、新增的空变量与前端 CSP 变量外无变化。
- TLS：TLS 1.2 / 1.3、HTTP/2、会话缓存；证书目录 `GATEWAY_TLS_DIR` → `/etc/nginx/tls`（未设置时挂仓库内的空目录 `deploy/docker/nginx/tls-none`）。
- 来源 IP：`GATEWAY_REALIP_FROM` 支持多个网段。网关直接作为 Cloudflare 源站时，客户端 IP 由 Cloudflare 追加在 X-Forwarded-For 中，必须信任 Cloudflare 网段，否则按 IP 的限流与风控（OTP 发送、风控频率）会把全部用户算成少数几个 Cloudflare 边缘地址。`prod.env` 只列 Cloudflare 公布的网段（https://www.cloudflare.com/ips/ ；部署前用 `curl -s https://www.cloudflare.com/ips-v4` 与 `/ips-v6` 核对，变更时同步更新），**不含** Docker 网桥网段 `172.16.0.0/12`：本机连接与经 IPv6 / userland proxy 转发的连接来源都是网桥地址，信任它等于允许直连源站的人伪造 X-Forwarded-For。
- 小图（cn-#135）：`templates/image-variants.inc.template` 由 `render-gateway.sh` 插入 static 主机与旧端口 8000（`GATEWAY_LEGACY_MEDIA=1` 时，前缀 `/{桶}`），转给内网的 `imgproxy` 容器。
  - 结果缓存在网关卷 `gateway-cache`（上限 2 GB，30 天没人访问就清），响应 `max-age=2592000`；图片对象键不复用，不需要主动清缓存。确要清时在网关容器内删 `/var/cache/nginx/shop-img/*`，经 Cloudflare 的站点再清一次 Cloudflare 缓存。
  - `imgproxy` 没起、原图损坏或超过 5000 万像素时退回原图，只缓存 1 分钟。检查：`docker compose ps imgproxy`、`docker compose logs imgproxy`。响应的 `content-type` 是 `image/webp` 说明小图生效。
  - 临时关掉小图：把 `IMAGE_VARIANT_BASES` 设为空格后重建 buyer-web，页面全部用原图。
- 生产冒烟：`deploy-prod.sh` 用 `curl --connect-to` 直连本机网关的域名端口、按真实主机名走虚拟主机（不校验证书：Origin 证书只被 Cloudflare 信任）；`smoke.sh` 新增 `--open`（在开放平台检查 Agent 发现入口，并确认买家站不暴露回调与发现入口）、`--connect-to`、`--insecure`。

## 5. Cloudflare（需要用户操作）

### DNS 记录

源站 = 生产 Docker 主机的公网 IP（`<origin-ip>`）。staging 上线到独立主机时同理，记录名加 `.staging`。

| 类型 | 名称 | 内容 | 代理 | 说明 |
| --- | --- | --- | --- | --- |
| A | `@` | `<origin-ip>` | 开（橙云） | 裸域；网关 301 到 www（也可用 Cloudflare Redirect Rule 在边缘跳转，二选一） |
| A | `www` | `<origin-ip>` | 开 | 买家站 |
| A | `admin` | `<origin-ip>` | 开 | 管理后台；建议加 WAF 自定义规则按办公 IP 放行，或 Cloudflare Access（安全基线 §10 IP 白名单） |
| A | `seller` | `<origin-ip>` | 开 | 商家后台；第一家商家入驻前再建即可，没建时不影响其他站点（部署预检只提醒证书没覆盖它） |
| A | `open` | `<origin-ip>` | 开 | 开放平台 |
| A | `hooks` | `<origin-ip>` | 开 | 回调。**关闭 Bot Fight Mode**（免费版无法按路径豁免，会拦截 Stripe / EasyPost 的服务器请求），或在 Super Bot Fight Mode / WAF 中对 `hooks.{base}` 加 Skip 规则；不要开 “Under Attack” / 质询。回调本身逐条验签 |
| A | `static` | `<origin-ip>` | 开 | 商品图；Cache Rule：`hostname eq static.{base}` → Eligible for cache，Edge TTL 1 天 |
| A | `media` | `<origin-ip>` | 开 | 直传；Cache Rule：Bypass cache（签名 URL 不可缓存）。免费版单次上传上限 100 MB，图片足够 |
| A | `go` | `<origin-ip>` | 开 | 短链与 link-in-bio（平台 SPI C1）。迁 AWS 后改 CNAME 到独立的 CDN 部署 |
| A | `b2b-api` | `<origin-ip>`（或 Cloudflare Tunnel） | 开 | B2B 官网接口。边缘（Cloudflare Worker / Transform Rule）附加 `X-Edge-Key` 与 `X-Edge-Client-IP`；B2B 部署档只建 `admin`、`b2b-api`、`media` 三条记录 |
| — | `ops` | — | — | **不建公网记录**：运维经 SSH 隧道 / VPN，本机 hosts（SwitchHosts）把 `ops.{base}` 指向隧道端；网关另有来源白名单 |
| CNAME / MX / TXT | 邮件相关 | 见第 8 节 | 关（灰云） | DKIM CNAME 必须灰云；MX / TXT 不能代理 |

IPv6：**不要加 AAAA 记录**。网关只绑 IPv4（`0.0.0.0:80 / 443`）；若改为同时监听 IPv6，Docker 经 userland proxy 转发 v6 流量，容器看到的来源变成网桥地址，ops 白名单（含 `172.16.0.0/12`，供 SSH 隧道访问）会被绕过。Cloudflare 对访客仍提供 IPv6（边缘双栈，回源走 IPv4）。

### SSL/TLS 设置

- SSL/TLS 加密模式：**Full (strict)**（Cloudflare 校验源站证书；不要用 Flexible：源站明文、后端会以为是 http）。
- Edge Certificates：Always Use HTTPS 开、Minimum TLS Version 1.2、Automatic HTTPS Rewrites 开；HSTS 不在 Cloudflare 开（网关已下发，见下）；`includeSubDomains` / preload 先不开，staging 子域稳定后再考虑。
- 安全响应头的来源（staging 走查 SEC7-1，变更 iteration-5 #792）：`Strict-Transport-Security` 只由网关下发一条，值 `max-age=31536000`，只在 https（上游代理给的 `X-Forwarded-Proto: https` 或网关自己终止 TLS）时下发，旧端口 8000 / 8001（http）不下发；后端、buyer-web、admin-web、MinIO 自带的 HSTS 在网关去掉（`proxy.inc` / `edge-clean.inc` 的 `proxy_hide_header`）。`X-Content-Type-Options`、`Referrer-Policy`、`X-Frame-Options` 以应用下发的为准，网关只给上游没带的响应（网关自己的 404 / 429 页、静态资源）补上（`gateway.conf.template` 的 map）。每个响应每个头只出现一次。
- **二级子域的边缘证书**：Universal SSL 只覆盖 `{base}` 与 `*.{base}`，不覆盖 `www.staging.{base}` 这类二级子域。staging 上 Cloudflare 时三选一：购买 Advanced Certificate Manager 为 `*.staging.{base}` 签边缘证书；或 staging 记录灰云 + 源站用 Let's Encrypt `*.staging.{base}`；或改用一级名（如 `www-staging.{base}`，用 `SHOP_HOST_*` 逐项覆盖即可）（#175，以后配 staging 时由用户选）。
- 源站防绕过（建议）：主机防火墙 443 / 80 只放行 Cloudflare 网段（与 `GATEWAY_REALIP_FROM` 同一份列表），或开启 Authenticated Origin Pulls。开启后不能再有灰云的 A 记录指向本机。

### 源站证书（二选一）

1. **Cloudflare Origin CA 证书**（推荐，免续期）：SSL/TLS → Origin Server → Create Certificate，主机名 `{base}, *.{base}`，有效期 15 年，RSA 2048。把证书保存为 `fullchain.pem`、私钥保存为 `privkey.pem`，放到生产主机 `/etc/shop/tls/`（`chmod 600 privkey.pem`，属主为部署用户），即 `GATEWAY_TLS_DIR`。只被 Cloudflare 信任：所有记录必须橙云。
2. **Let's Encrypt（DNS-01）**：用 Cloudflare API Token（权限 Zone.DNS:Edit，只限本 zone）+ certbot `dns-cloudflare` 插件或 acme.sh 签 `{base}` + `*.{base}`，部署钩子把证书复制到 `GATEWAY_TLS_DIR` 后执行 `docker compose … up -d --no-deps --force-recreate gateway`（证书 90 天，自动续期）。公网信任，灰云记录也可用。

部署预检检查：证书目录可读、证书覆盖全部主机名（`openssl x509 -checkhost`，ops 除外，seller 没覆盖时只提醒；含 `go.{base}`、`b2b-api.{base}`；B2B 部署档只核对 admin / b2b-api / media）、30 天内过期告警。`go.{base}` 是一级子域，`*.{base}` 的 Origin 证书与本机自签证书（`*.{base}`、`*.staging.{base}`、`*.dev.{base}`）都已覆盖，不用重签。

## 6. 外部服务登记的地址（需要用户操作）

| 服务 | 地址 |
| --- | --- |
| Stripe Dashboard（live）webhook | `https://hooks.{base}/webhooks/stripe`（事件清单见 [prod-docker.md](prod-docker.md) 第 3 节第 9 步） |
| EasyPost webhook | `https://hooks.{base}/webhooks/logistics/easypost` |
| 客服工具（选定后） | `https://hooks.{base}/webhooks/support/{code}/{连接 id}`（一期桩：`/webhooks/support/stub/support-stub`；旧路径 `/webhooks/support/{provider}` 是默认连接的别名，平台 SPI 计划 M2）；侧栏 `https://admin.{base}/api/admin/v1/cs/tool-sidebar/{provider}` |
| Google OAuth 客户端 | 已获授权的重定向 URI：`https://www.{base}/api/buyer/v1/auth/google/callback`；JavaScript 来源 `https://www.{base}` |
| Apple 登录（启用时） | Return URL：`https://www.{base}/api/buyer/v1/auth/apple/callback`；Domain：`www.{base}` |
| Apple Pay 域名验证（启用钱包时） | Stripe Dashboard 登记 `www.{base}` |
| 开放平台 / Agent | 技能包与发现入口 `https://open.{base}/.well-known/agent-skills.json`、`https://open.{base}/llms.txt` |

## 7. 本机验证（SwitchHosts + 自签证书）

1. 生成证书（输出到仓库外，缺省 `~/.config/yuanyuan/certs/{base}/`；已有 CA 时复用，只重签叶证书）：

   ```bash
   scripts/ops/gen-local-certs.sh                 # 或 --base example.test --out <目录>
   ```

   证书：本地 CA + 叶证书，SAN `{base}`、`*.{base}`、`staging.{base}`、`*.staging.{base}`、`dev.{base}`、`*.dev.{base}`，EKU serverAuth，825 天（macOS 上限）。脚本最后打印 hosts 行与信任命令。
2. 信任本地 CA（只需一次）：`sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain ~/.config/yuanyuan/certs/vsmall.cc/ca.pem`；Firefox 另在证书管理器导入 `ca.pem`。
3. SwitchHosts：新建“本地方案”，粘贴后启用：

   ```text
   # yuanyuan local (vsmall.cc)
   127.0.0.1 vsmall.cc www.vsmall.cc admin.vsmall.cc seller.vsmall.cc open.vsmall.cc hooks.vsmall.cc static.vsmall.cc media.vsmall.cc ops.vsmall.cc go.vsmall.cc b2b-api.vsmall.cc
   127.0.0.1 staging.vsmall.cc www.staging.vsmall.cc admin.staging.vsmall.cc seller.staging.vsmall.cc open.staging.vsmall.cc hooks.staging.vsmall.cc static.staging.vsmall.cc media.staging.vsmall.cc ops.staging.vsmall.cc go.staging.vsmall.cc b2b-api.staging.vsmall.cc
   127.0.0.1 dev.vsmall.cc www.dev.vsmall.cc admin.dev.vsmall.cc seller.dev.vsmall.cc open.dev.vsmall.cc hooks.dev.vsmall.cc static.dev.vsmall.cc media.dev.vsmall.cc ops.dev.vsmall.cc go.dev.vsmall.cc b2b-api.dev.vsmall.cc
   ```

   **正式 DNS 上线后停用该方案**，否则本机会一直解析到 127.0.0.1、看不到线上站点。
4. staging 开启域名方式：在 `~/.config/yuanyuan/staging.secrets` 加 `GATEWAY_TLS_DIR=$HOME/.config/yuanyuan/certs/vsmall.cc`（写绝对路径），然后 `SHOP_DOMAIN_MODE=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh`。访问 `https://www.staging.vsmall.cc:9443`、`https://admin.staging.vsmall.cc:9443`；旧端口 9000 / 9001 照常可用。dev 同理（`www.dev.…:8443`）。本机 dev 与 staging 同机，各自用非标准端口，所以地址带端口；独立主机上用 443 时把 env 里的 `SHOP_PUBLIC_PORT` 去掉、端口改回 80 / 443。
5. 网关改动后的回归检查（不需要应用镜像与数据库，用回显容器代替上游）：`scripts/ops/gateway-domain-check.sh --certs ~/.config/yuanyuan/certs/vsmall.cc`。

### 本机验证记录（2026-11-02）

环境：临时 compose 项目 `i4dom-stg` / `i4dom-prod` / `i4dom-plain`（`compose.yaml` + `deploy/compose.domains.yaml` + 回显覆盖：web / buyer-web / admin-web / minio / lgtm 换成回显 nginx，返回服务名、端口、Host、方法、URI 与转发头），网关为真实的模板与渲染脚本；自签证书由 `gen-local-certs.sh` 生成到 `~/.cache/i4dom-certs`；请求用 `curl --resolve <主机名>:<端口>:127.0.0.1` + `--cacert ca.pem`，未改 `/etc/hosts`。脚本即 `scripts/ops/gateway-domain-check.sh`。结果 **58 / 58 通过**，容器与网络已删除。

| 场景 | 检查 | 结果 |
| --- | --- | --- |
| A staging 形态（`SHOP_ENV_SUBDOMAIN=staging`、自签 TLS、旧端口保留） | www 首页 → buyer-web（证书校验通过、`X-Forwarded-Proto: https`）；`/api/buyer` → web:8080；`/healthz` → web:8081 readiness | 通过 |
| | www 上 `/webhooks/stripe`、`/open/…`、`/.well-known/agent-skills.json`、`/llms.txt`、`/api/admin/…` | 均 404 |
| | www 上伪造 `X-Forwarded-For: 6.6.6.6` | 被网关覆盖为真实对端地址 |
| | 裸域 `staging.{base}/p/a?x=1` | 301 → `https://www.staging.{base}:19443/p/a?x=1` |
| | `http://www…:19480/cart` | 301 → https 同路径 |
| | admin：首页 → admin-web、`/api/admin` → web；`/api/buyer`、`/webhooks` | 200 / 200；404 / 404 |
| | open：`/open/listing/v1/spec`、`/skills/…`、`agent-skills.json`、`llms.txt`、`/v3/api-docs/open` → web；`/v3/api-docs`、`/api/buyer`、`/` | 200 ×5；404 ×3 |
| | hooks：POST `/webhooks/stripe`、`/webhooks/logistics/easypost` → web；`/api/buyer/…`、`/` | 200 ×2；404 ×2 |
| | static：`/product/a/b.jpg` → minio `/shop-media/product/a/b.jpg`（Host `minio:9000`，Authorization / Cookie 被清空）；`/aftersale/x.jpg`、`/shop-media/aftersale/…?X-Amz-Signature=…`；PUT `/product/…` | 200；404 ×2；403 |
| | media：带签名 PUT → minio（Host 与 URI 含查询串原样）；无签名 GET；OPTIONS 预检；桶外路径 | 200；403；200；404 |
| | ops（本机来源在缺省白名单） | 200 → lgtm:3000 |
| | 未知 Host、直接用 IP 访问 https、prod 主机名访问 staging 网关 | TLS 握手拒绝 |
| | 未知 Host 访问 80 | 444（断开） |
| | 旧端口：8000 `/webhooks/stripe`、`/.well-known/agent-skills.json`，8001 `/api/admin/…` | 200 ×3（兼容不变） |
| | TLS 1.1 | 拒绝 |
| B prod 形态（无环境子域、旧端口关闭、ops 白名单 `10.255.255.255/32`） | www → buyer-web；裸域 https 301 → www；裸域 http 301 → https 裸域；hooks `/api/buyer` | 200；301；301；404 |
| | ops 来源不在白名单；旧端口 8000 | 403；无监听 |
| | `curl -k --connect-to ::127.0.0.1:19443 https://www.{base}/healthz`（部署脚本本机冒烟的方式） | 200 |
| C 网关不终止 TLS（上游代理终止） | www 经 80 → buyer-web；裸域带 `X-Forwarded-Proto: https` 时 301 → `https://www…`；443；未知 Host | 200；301；未监听；444 |
| D 配置错误 | `GATEWAY_TLS=1` 缺证书；主机名重复；`GATEWAY_REALIP_FROM` 含 `;include …` | 网关均拒绝启动并给出原因 |

真实 MinIO 验证 `media.{base}`（临时项目 `i4dom-minio`：同样的网关 + compose.yaml 中真实的 MinIO，SigV4 查询签名用标准库脚本生成，凭证为 compose 的开发缺省值）：

| 检查 | 结果 |
| --- | --- |
| 预签名 PUT 对象经 `https://media.staging.{base}:19443/shop-media/aftersale/k1.txt` | 200 |
| 预签名 GET 同一对象 | 200，内容一致（网关原样透传 Host 与 URI，签名有效） |
| 签名时 Host 不带端口、请求带端口 | 403（SignatureDoesNotMatch） |
| 篡改签名最后一位 | 403 |
| 无签名 GET | 403（网关拦截） |
| CORS 预检（`Origin: https://admin.staging.{base}:19443`，PUT） | 204，`Access-Control-Allow-Origin` 回显该源、`Allow-Methods: PUT`（MinIO 缺省 CORS） |
| 匿名经 `static` 读私有前缀 `aftersale/` | 404 |

其他：

- admin-web 镜像本地构建后运行：`CSP_IMG_SRC` / `CSP_CONNECT_SRC` 生效（`img-src 'self' data: https://static.{base}; connect-src 'self' https://media.{base}`），不传时只允许同源；非 root 下模板渲染正常。
- buyer-web `next build` 后以 standalone 方式运行（`CSP_IMG_SRC=https://static.{base}`）：`/checkout` 的 CSP 为 `img-src 'self' data: https://*.stripe.com https://static.{base}`，确认是运行时读取、未在构建时内联。
- `deploy-prod.sh --check`（空的演练 secrets 目录）：列出证书目录缺失等缺项并以 3 退出；`docker compose config` 核对 prod 的后端 / 前端 / Grafana 环境均为推导出的 https 域名地址、网关只映射 `0.0.0.0:80 / 443`。
- 验证用的自签证书与 CA（`~/.cache/i4dom-certs`）与全部临时容器、网络已删除。

未在本机验证（外部条件）：Cloudflare 真实代理链路（橙云下的 X-Forwarded-For 还原、Full (strict) 与 Origin 证书）、Stripe / EasyPost 回调经 `hooks.{base}` 到达、真实浏览器在域名方式下的直传与登录（需要 SwitchHosts + 信任 CA 后由人操作），需在 DNS 与生产主机就绪后由协调人按第 5、6 节验证并补记录。

### 本机验证记录：短链站点 go.{base}（2026-11-16，平台 SPI C1）

`scripts/ops/gateway-domain-check.sh --certs ~/.config/yuanyuan/certs/vsmall.cc --prefix gwc1`（临时项目 `gwc1-*`，回显上游，结束删除；证书由 `gen-local-certs.sh` 新生成）：全部 **94 / 94 通过**（含原有检查）。新增检查：

| 场景 | 检查 | 结果 |
| --- | --- | --- |
| A staging 形态 | `go…/9QxT` 带 Cookie → web `/go/9QxT`，上游收到的 Cookie 为空；10 位短码带查询串 → `/go/AbC123xyZ0?s=ig` | 200（转发到后端） |
| | 回显上游写 `Set-Cookie`：www `/api/buyer` 透传（对照），go 短码响应不含 | 通过 |
| | go 上 `/api/buyer/…`、`/`、3 位 `/abc`、11 位短码、`/9QxT/x`、`/go/9QxT`、`/webhooks/stripe` | 均 404 |
| | go 上 POST `/9QxT` | 403 |
| | go `/bio`、`/_next/static/…` → buyer-web；www `/go/9QxT` → buyer-web（不转后端）；旧端口 8000 `/go/9QxT` → web（不转发 Cookie） | 200 |
| B prod 形态 | `go.vsmall.cc/9QxT` → web；`http://go.vsmall.cc/9QxT` 301 → https | 200；301 |
| E 限流（`GATEWAY_GO_RATE=1r/m`、`BURST=1`） | 第 1、2 次 → web；第 3 次 429；旧端口 8000 `/go/` 同一 IP 也 429；`/bio` 不受影响 | 200 ×2；429 ×2；200 |
| D 配置错误 | `GATEWAY_GO_RATE` 含 `;include …`；`SHOP_HOST_GO` 为空 | 网关均拒绝启动，原因分别为速率格式与缺少 `SHOP_HOST_GO` |

## 8. 邮件（SES）DNS 记录建议（需要用户操作）

发件人 `system@{base}`；退信域（SES Custom MAIL FROM）`bounce.{base}`。所有邮件记录在 Cloudflare 上都是 **DNS only（灰云）**。

| 类型 | 名称 | 内容 | 说明 |
| --- | --- | --- | --- |
| CNAME ×3 | `<token>._domainkey` | `<token>.dkim.amazonses.com` | SES 控制台 Verified identities → 添加域名 `{base}` → Easy DKIM（RSA 2048）给出的 3 条，原样填写 |
| MX | `bounce` | `10 feedback-smtp.<region>.amazonses.com` | Custom MAIL FROM 域，`<region>` 与 SES 所在区域一致（如 `us-east-1`） |
| TXT | `bounce` | `v=spf1 include:amazonses.com ~all`（SES 文档推荐写法） | MAIL FROM 域的 SPF（SPF 校验的是信封发件人，即 bounce 域；与 From 的组织域对齐即满足 DMARC） |
| TXT | `_dmarc` | `v=DMARC1; p=none; rua=mailto:dmarc@{base}; adkim=r; aspf=r; pct=100` | 先 `p=none` 观察 2–4 周报告，确认只有 SES 与现有邮箱在发信后改 `p=quarantine`，再到 `p=reject` |
| TXT | `@` | 已有 SPF 时**合并**，不要新增第二条 | 裸域的 SPF 只与“用 `@{base}` 作为信封发件人”的发信方有关（如 `alert@` 所在的邮箱服务）。同一个名字只能有一条 `v=spf1` 记录，两条会使 SPF 失效；`alert@{base}` 现有的 MX / SPF 保持不动 |

注意：

- SES 新账号在沙箱中只能发给已验证地址，上线前申请移出沙箱（同时说明退信与投诉处理：设计“退信与投诉回调写抑制名单”）。
- 退信口径（变更 iteration-5 #290）：`SuppressionApi` 的写入来源是 SES 退信与投诉（SNS → `/webhooks/…`，随 SES 账号落地），SMTP 同步错误不写抑制名单。回调上线前保持 SES 账号级抑制列表开启，并在控制台监控退信率（SES 超过 5% 预警、10% 可能暂停发信）。
- 事务类与营销类邮件分子域（设计“通知与统计”）：营销上线时另建如 `news.{base}` 的 SES 身份与 DKIM，不与 `system@` 共用信誉。
- `rua` 收件箱 `dmarc@{base}` 需要真实可收信（或用 Cloudflare 的 DMARC Management 免费汇总报告，记录由 Cloudflare 给出）。
- Grafana 告警邮件（`GF_SMTP_FROM`）可用同一发信域，如 `alerts@{base}`。
