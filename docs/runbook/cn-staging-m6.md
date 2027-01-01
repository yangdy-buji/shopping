# 中国站 staging（临时在 m6 上，2026-12-04 起）

用户 2026-12-04 同意（变更 cn-#50）：阿里云环境（C5-1）就绪前，中国站 staging 整套先部署在 m6（12 核 / 16GB Mac，Colima 8 CPU / 12GB / 100GB）上演练。m6 同时是第二条门禁通道，两者错开运行（第 3 节）。阿里云就绪后中国站 staging 迁过去，本页作废。

## 1. 地址

| 用途 | 地址 |
| --- | --- |
| 买家站、买家接口、商品图（开发联调，公网） | https://uxapp.yangdy.com （接口 `/api/buyer/v1`，图片 `/shop-media/…`；cn-#79，见第 1.1 节） |
| 买家站（内网） | http://m6.lykoi-qilin.ts.net:9010 （只在 tailnet 内可达；运维与演示脚本用，不再给小程序用） |
| 管理后台 | https://admin.vsshop.cn （只开内网，见第 1.3 节）；备用 http://m6.lykoi-qilin.ts.net:9011 |
| 商品图（MinIO） | http://m6.lykoi-qilin.ts.net:29100 |
| Mailpit | http://m6.lykoi-qilin.ts.net:28025 |
| 短信模拟服务（验证码；cn-#105 起短信真发到手机，只在临时换回模拟服务时有内容） | `curl 'http://m6.lykoi-qilin.ts.net:22121/_mock/messages?phone=<手机号>'` |
| 快递鸟模拟服务（打单、轨迹） | `curl http://m6.lykoi-qilin.ts.net:22122/_mock/orders`；推进轨迹 `curl -X POST 'http://m6.lykoi-qilin.ts.net:22122/_mock/tracks/<运单号>/advance?state=1'`（1 揽收、2 在途、202 派件、3 签收） |
| 微信支付模拟服务（付款、退款、对账） | 2026-12-27 起后端接的是正式微信支付（cn-#134），**付款真扣钱**，模拟服务只在换回模拟时才用：模拟付款页 http://m6.lykoi-qilin.ts.net:22120/_mock/pay；`curl http://m6.lykoi-qilin.ts.net:22120/_mock/orders`；回调结果 `/_mock/notifications`；退款缺省 3 秒后成功，`curl -X POST 'http://m6.lykoi-qilin.ts.net:22120/_mock/refunds/<退款单号>/result?status=ABNORMAL'` 定异常 |
| 微信登录（小程序换 openid 与手机号，cn-#59） | 2026-12-27 起接正式小程序（cn-#134），下面的模拟办法只在换回模拟时可用：后端经 wechatpay-mock 换码：开发者工具 `wx.login` 的任意 code 对应同一个微信用户，code 传 `mock-<名字>` 模拟其他用户；`bind-phone` 的 `phoneCode` 传 11 位手机号即绑到该号码。见 `docs/runbook/cn-wechat-login.md` |
| 支付宝（正式环境，cn-#131） | 结算页选支付宝会跳到支付宝正式收银台，**付款真扣钱**；测试下单不要付款，规则与换回沙箱的办法见 `docs/runbook/cn-alipay.md`。付款通知经 `https://www.vsshop.cn/webhooks/…` 回来。模拟服务仍在 http://m6.lykoi-qilin.ts.net:22123，但后端不再用它 |
| 诺诺模拟服务（电子发票） | `curl http://m6.lykoi-qilin.ts.net:22124/_mock/invoices`；立即定结果 `curl -X POST 'http://m6.lykoi-qilin.ts.net:22124/_mock/invoices/<订单号>/result?status=22&reason=测试'`；令牌换取次数 `/_mock/tokens` |
| MySQL / Redis / OpenSearch | m6 本机回环 23306 / 26379 / 29200 |

compose 项目 `shop-cn-staging`，env 文件 `deploy/env/cn-staging.env`，后端站点变量 `deploy/env/cn-staging.site.env`（主机白名单 `SITE_HOSTS`、短信模拟服务地址）。m6 上的部署目录 `~/shop-deploy/cn-staging`（git 仓库，与 vs 的 staging 同一做法），secrets 与版本记录在 m6 的 `~/.config/yuanyuan/cn-staging.secrets`、`cn-staging.releases`。

### 1.1 公网入口 uxapp.yangdy.com（开发联调用，cn-#79、#80）

用户 2026-12-21 同意暂时用 `uxapp.yangdy.com` 给小程序真机联调，不再把 Tailscale 名给小程序用。只在开发阶段用，正式发布走线上的应用与服务器。

- **链路**：`uxapp.yangdy.com` → mw-gateway 的内网入口（开了外网访问，入口由用户在 mw-gateway 里配置）→ m6 内网地址 `http://192.168.31.30:9010`（商城网关的买家端口）。不为它单独建 Cloudflare 隧道。
- **一个域名同时走买家站与图片**：`GATEWAY_LEGACY_MEDIA=1` 让商城网关的买家端口转发 `/shop-media/` 到 MinIO（公开前缀 `product/`、`assets/` 匿名只读，其余要带签名），所以内网入口只需指向 9010 一个端口。管理后台（9011）、Mailpit、各模拟服务不经这个入口。
- **环境设置**：`deploy/env/cn-staging.env` 的 `PUBLIC_BUYER_URL`、`S3_PUBLIC_ENDPOINT`（商品图前缀即 `https://uxapp.yangdy.com/shop-media`）、`GATEWAY_LEGACY_MEDIA`；`cn-staging.site.env` 的 `SITE_HOSTS` 与 `ALIPAY_RETURN_URL`。改后重新部署生效。
- **小程序**：2026-12-26 起接口改用 `https://www.vsshop.cn`（1.2 节）。图片与直传也改走 `www.vsshop.cn`（cn-#123）；以前存的图片地址仍是 `uxapp.yangdy.com`，所以这个入口还不能停。
- **轮播图**：首页配置里的图片要写完整地址；种子脚本带 `SEED_ASSET_BASE=https://uxapp.yangdy.com` 运行时写成绝对地址。
- **入口不通时先看**：门禁在 m6 上跑的时候中国站 staging 会停（约 25 分钟），这期间 9010 连不上，属正常；`ssh m6 'docker ps | grep cn-staging-gateway'` 确认网关在跑。
- **停用**：在 mw-gateway 里关掉该入口的外网访问或删除入口；环境文件去掉上面三行后重新部署。
- **注意**：这个环境的支付、短信、物流、发票都是模拟服务，公网可达后任何人都能访问，只在联调期间开。

### 1.2 备案域名 vsshop.cn（cn-#82）

`vsshop.cn` 2026-12-22 备案完成（用户告知），中国站 staging 同时接受 `www.vsshop.cn` 与 `vsshop.cn`。

- **链路**：域名解析到公网网关 `8.136.107.173`（prod-ali，Nginx 终止 TLS，泛域名证书 `*.vsshop.cn`，转给本机 frps）→ 内网网关 pkc 上的 frpc（由 mw-gateway 配置，两个主机名各一条代理）→ 直连 m6 `http://192.168.31.30:9010`。不经 Cloudflare。
- **网关入口**：用 mw-gateway 的入口工具（`/mcp` 的 `gateway_internal_entry_create`，`openExternalAccess=true`；证书绑定的解析服务是阿里云时自动走 FRP）为两个主机名各建一个入口。前提是 mw-gateway「系统设置」的入口域名后缀白名单里有 `vsshop.cn`。
- **平台设置**：`deploy/env/cn-staging.site.env` 的 `SITE_HOSTS` 加两个主机名（否则返回“该站点不由本服务提供”）。`PUBLIC_BUYER_URL`、`S3_PUBLIC_ENDPOINT` 是 `https://www.vsshop.cn`（cn-#123）；库里以前存的图片地址没替换，要停用 `uxapp.yangdy.com` 时先替换并重建搜索索引。
- **以后再加对外域名**（cn-#83）：不用改 `SITE_HOSTS` 重新部署，在管理后台“系统设置 / 参数与功能开关”把域名加进 `site.extra-hosts`（逗号分隔）即时生效；网关侧只要域名有公网证书覆盖就能建入口。
- **看到英文“Not Found / frp”页**：说明 frps 当时连不到 m6 的 9010，两个主机名都会遇到，通常几秒到一分钟自行恢复。原因依次看：部署重建了网关（cn-#100 起只在网关配置有变化时才重建）、门禁在跑（中国站 staging 停约 25 分钟）、凌晨家庭宽带重拨。正式环境不经过这条链路。
- **验证**：`curl --resolve www.vsshop.cn:443:8.136.107.173 https://www.vsshop.cn/api/buyer/v1/catalog/home`。

### 1.3 管理后台域名 admin.vsshop.cn（cn-#101）

用户 2026-12-23 决定：后台用 `admin.vsshop.cn`，在 mw-gateway 上配置，**只开内网、不开外网**（网关入口没有访问限制，开外网后任何人都能打开登录页）。

- **入口**：mw-gateway 内网入口 `admin.vsshop.cn` → `http://192.168.31.30:9011`，HTTPS 开，泛域名证书 `*.vsshop.cn`，外网访问关。
- **解析**：公网对 `*.vsshop.cn` 有泛解析，指向公网网关，那里没有这个入口，会看到 frp 的英文 404 页。要用后台的电脑须能连到内网网关（内网或 Tailscale），并在 hosts（或 SwitchHosts）加一行 `192.168.31.25 admin.vsshop.cn`。
- **验证**：`curl --resolve admin.vsshop.cn:443:192.168.31.25 https://admin.vsshop.cn/api/admin/v1/auth/config` 应为 200；换成 `8.136.107.173` 应为 404。

### 1.4 后台员工登录走 Passport（cn-#102）

用户 2026-12-24 决定：测试站后台登录改走 Passport。应用键 `shopping-cn-staging`，客户端 `shopping-admin-cn-staging`，地址都用 `admin.vsshop.cn`。完整规则见 `docs/runbook/passport-staff-login.md`；测试站不导入本地员工（只有初始管理员和演示账号），省去打开 Passport 导入开关和重启 Passport，员工首次登录时自动建账号。

1. **登记**（Passport 全局管理员本人）：登录 https://passport.yangdy.com ，在该页面的开发者工具控制台粘贴执行下面的脚本。它登记应用和客户端、绑定并启用权限管理，弹窗显示一次客户端密钥。

   ```js
   (async () => {
     const csrf = await (await fetch('/api/csrf')).json();
     const send = async (method, path, body) => {
       const r = await fetch(path, { method, headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token }, body: JSON.stringify(body) });
       const j = await r.json().catch(() => ({}));
       if (!r.ok) throw new Error(`${path} ${r.status} ${j.error || ''} ${j.message || ''}`);
       return j;
     };
     const app = 'shopping-cn-staging', client = 'shopping-admin-cn-staging', admin = 'https://admin.vsshop.cn';
     const apps = await (await fetch('/api/admin/applications')).json();
     if (!apps.some((a) => a.appKey === app)) {
       await send('POST', '/api/admin/applications', { appKey: app, name: '中国站测试环境后台', schemaKey: 'empty-v1', enabled: true });
     }
     const created = await send('POST', '/api/admin/clients', {
       name: client, type: 'CONFIDENTIAL_WEB', requirePkce: true, mfaPolicy: 'REQUIRED',
       authorizationGrantTypes: ['authorization_code', 'client_credentials'],
       scopes: ['openid', 'profile', 'email', 'permissions', 'rbac.catalog', 'rbac.read', 'rbac.import'],
       redirectUris: [`${admin}/api/admin/v1/auth/passport/callback`],
       postLogoutRedirectUris: [`${admin}/login`],
       eventEndpoint: `${admin}/api/admin/v1/auth/passport/events`,
     });
     prompt('登记成功。复制这个密钥（只显示一次）', created.clientSecret);
     await send('PUT', `/api/admin/clients/${client}/profile-policy`, { appKey: app, readableFields: [], legacyChunfeng: false });
     await send('PUT', `/api/admin/apps/${app}/rbac`, { enabled: true, requireMembership: true });
     console.log('全部完成');
   })().catch((e) => console.error('没有完成：', e.message));
   ```

2. **存密钥**（本人）：追加到 m6 的 secrets 文件，密钥不进仓库、不发到聊天里。

   ```bash
   ssh -t m6 'bash -c "read -rsp 粘贴密钥后回车: s; { echo; echo PASSPORT_CLIENT_SECRET=\$s; } >> ~/.config/yuanyuan/cn-staging.secrets; echo; echo 已保存"'
   ```

3. **切换**：在 m6 的 `~/.config/yuanyuan/cn-staging.local.env` 写 `STAFF_AUTH_MODE=PASSPORT`，部署（第 2 节）。web 日志出现 `passport permission catalog registered` 即权限目录已登记。
4. **加成员**：在 Passport 控制台的“中国站测试环境后台”应用下把员工加为成员，给预设角色 `admin` 等，再从 https://admin.vsshop.cn/login 登录。
5. **核对**：`/api/admin/v1/auth/config` 返回 `"mode":"PASSPORT"`；登录、退出各走一遍。
6. **一键登录测试账号**（2026-12-24 已对 14 个 `walk-*` 账号设好，下面是新增账号或重建时的步骤）：
   1. “用户管理”编辑 `walk-admin`，打开“测试账号”；
   2. 在“中国站测试环境后台”应用下把 `walk-admin` 加为成员，给角色 `admin`；
   3. “客户端管理 → `shopping-admin-cn-staging` → 安全”打开“允许管理员以测试账号一键登录”，地址填 `https://admin.vsshop.cn/api/admin/v1/auth/passport/start?return=/`；
   4. 回到“用户管理”，点 `walk-admin` 行的“一键登录”，新标签页应直接进入后台，右上角是 `walk-admin`。

   打开的电脑须能访问 `admin.vsshop.cn`（只开内网）。以后其他测试员工只做前两步。第 2 步加敏感角色时，Passport 要求操作人 5 分钟内验证过身份；验证期间不要在另一个标签页操作 Passport。

- **后端连 Passport**：m6 的容器访问不了内网网关 192.168.31.25（宿主机可以），`deploy/compose.cn-staging.yaml` 给 web 与 worker 把 `passport.yangdy.com` 指到公网地址（cn-#104）。公网地址变了要改这个文件。不要用 Colima 的 DNS 设置来做：2026-12-23 试过，容器里大部分外部域名因此解析不了，重启虚拟机还卡住，测试站中断约 12 分钟。
- **账号变更推送**：Passport 要能访问 `https://admin.vsshop.cn`。公网到不了该域名，Passport 所在主机须加 hosts `192.168.31.25 admin.vsshop.cn`；没加时靠 15 分钟一次的对账，停用和改角色最多晚约 20 分钟生效。
- **演示脚本**：`scripts/demo/cn-site/` 的 `payment-chain.py` 用本地管理员登录，切换后后台部分不能跑；要跑时先切回。
- **切回**：把 `cn-staging.local.env` 里的那一行删掉，重新部署，原来的本地管理员照旧可用。

### 1.5 邀约内测（cn-#108）

所有人能浏览，只有受邀手机号能注册和下单。后台“系统设置 / 参数与功能开关”里三个参数，改了即时生效（页面公告最多晚 1 分钟）：

- `site.invite-only.enabled`：`true` 打开，`false` 关闭（关闭后公告条恢复为首页配置里的顶部公告）。
- `site.invite-only.phones`：受邀手机号，逗号分隔，如 `13800138000,13900139000`。加人时在末尾追加，整串一起保存；移出后该账号仍能登录和处理已有订单，不能再下单。审计记录里只留末 4 位，号码不要写进仓库。
- `site.invite-only.notice`：公告文案。

收到申请邮件后：把手机号加进名单，再人工回信。没有手机号的账号不能下单。测试账号、小程序联调账号要下单也得先加进名单；整链演示脚本用随机手机号注册，跑之前先关掉开关。部署脚本只在这几个参数从没被改过时写初始值，不会覆盖后台的改动。

### 1.6 商家后台域名 seller.vsshop.cn（iteration-5 #1079）

用户 2026-12-31 同意：商家后台用 `seller.vsshop.cn` 对外开放，给联营和入驻商家登录。

- **先后**：先部署含 #1079 的版本（没有账号的邮箱不再发验证码邮件），再开外网入口。
- **入口**：mw-gateway 内网入口 `seller.vsshop.cn` → `http://192.168.31.30:9013`，HTTPS 开，证书 `*.vsshop.cn`，**外网访问开**（与 `www.vsshop.cn` 同一做法，1.2 节）。公网解析由 `*.vsshop.cn` 泛解析覆盖，不用加记录；备案随 `vsshop.cn`，不用另办。`admin.vsshop.cn` 的入口不动，仍只开内网。
- **9013 只有商家后台**：放行 `/api/seller/` 与商家后台网页，其他 `/api/*` 一律 404，带路径护栏（`legacy.conf.template`）。
- **登录防护**：只有被邀请的邮箱收得到验证码；验证码 10 分钟有效、最多试 5 次；同一邮箱 60 秒一次、每天 30 次，同一 IP 每小时 20 次；停用员工、改角色、关闭商家立即生效。
- **先只开内网核对，再开外网**：内网网关对没配置的子域名会转到管理后台，所以必须明确指向 9013；内网打开的网页标题是 Seller Center、`/api/admin/v1/auth/config` 返回 404 之后，才打开外网访问。
- **来源 IP**：`GATEWAY_REALIP_FROM` 让按 IP 的限次用真实来源。部署后从公网访问一次带标记的路径，在商城网关访问日志里核对记下的地址就是访问者的公网地址。
- **验证**（应依次为 200、401、404、404）：

  ```bash
  for p in / /api/seller/v1/auth/session /api/admin/v1/auth/config /api/buyer/v1/catalog/home; do
    curl -s -o /dev/null -w "%{http_code} $p\n" --resolve seller.vsshop.cn:443:8.136.107.173 "https://seller.vsshop.cn$p"
  done
  ```

- **停用**：在 mw-gateway 关掉该入口的外网访问，内网仍可用。

## 2. 部署

```bash
DEPLOY_ENV=cn-staging scripts/deploy-dev-local.sh
```

- 与美国站 staging 一样先核对全量门禁（提交须等于或是 last-green 的祖先），再转到 `scripts/deploy-remote.sh`：把当前提交推到 m6 的部署目录，在 m6 上执行部署脚本。`SHOP_SKIP_FULL_GATE_CHECK=1` 显式跳过（记日志，只用于验证还没合并的部署改动）。
- 中国站（env 文件 `SHOP_SITE=cn`）与美国站的差别：后端 profile 叠加 `cn`（`SHOP_PROFILE_SUFFIX=,cn`）；只起中国渠道的模拟服务（profile `cn-mocks`，目前只有 `aliyun-sms-mock`）；迁移之后执行 `scripts/cn/init-site.sh`（启用 `vsshop.2c`、停用美国站与 B2B 身份、写站点参数，幂等，失败则中止部署）；首次部署生成短信模拟服务的随机 AccessKey（secrets 文件 `SHOP_SECRET_STAGING_ALIYUN_SMS_ACCESS_KEY_ID` / `_SECRET`）。
- 首次部署：部署目录还没有历史时，经 Tailscale 推送完整历史很慢（约 1MB/分钟）。先在 m6 上从门禁仓库取历史再部署，之后只推增量：`ssh m6 'mkdir -p ~/shop-deploy/cn-staging && cd ~/shop-deploy/cn-staging && { [ -d .git ] || git init -q; } && git fetch -q ~/gate/shopping.git "+refs/heads/*:refs/seed/*"'`。
- 买家站语言在镜像构建时固定（cn-#26）：env 文件 `SHOP_SITE_LOCALE=zh-CN` 经 compose 构建参数传给 buyer-web，镜像名带语言后缀（`shop-buyer-web-zh-cn:<提交>`），与美国站镜像互不顶替。
- 不起可观测性（lgtm / alloy），内存留给门禁。全套约 5.5GB。
- **m6 外网慢**：Maven 中央仓库约 80KB/s、Docker Hub 也慢，镜像构建曾两次卡在依赖下载 30 分钟。env 文件设 `MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public`（`app/Dockerfile` 的可选构建参数，写入容器内 settings.xml 并供 Maven wrapper 下载发行包；美国站不设，行为不变）。新的基础镜像（如升级 mysql / nginx 标签）先在 m6 上 `nohup docker pull <镜像> &` 拉好再部署。
- **小图服务镜像**（cn-#135）：m6 解析不了 Docker Hub 时拉不到 `darthsim/imgproxy`，部署只告警，页面退回原图。换版本前先在 vs 上按 arm64 拉好，再传过去：`docker save darthsim/imgproxy:<版本> | ssh m6 docker load`。
- **Alpine 软件源**：m6 访问 `cdn.alpinelinux.org` 常 TLS 失败，buyer-web / admin-web 镜像的 `apk upgrade` 构建失败；env 文件设 `ALPINE_MIRROR=https://mirrors.ustc.edu.cn/alpine`（前端 Dockerfile 的可选构建参数，不设时用镜像自带的源）。阿里云源 v3.25 `community` 缺 aarch64 索引（2026-12-05 实测 404），不用它。
- **Ubuntu 软件源**：m6 连不上 `ports.ubuntu.com`，后端镜像运行阶段的 `apt-get update` 失败（2026-12-23，之前靠构建缓存没暴露）；env 文件设 `UBUNTU_MIRROR=http://mirrors.aliyun.com`（`app/Dockerfile` 的可选构建参数，只写协议与主机，不设时用官方源，iteration-5 #1046）。
- **SSH 断开即部署中断**：部署全程在一条 ssh 会话里跑（Tailscale 经 DERP 中继，偶有断流）。中断后直接重跑部署脚本即可（构建有缓存、迁移幂等）；m6 长时间无响应时需人工到机器上查看。
- 首次部署的管理员账号在 m6 的 secrets 文件（`BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD`），首次登录绑定 TOTP。
- 其他操作：`scripts/deploy-remote.sh cn-staging exec docker compose ps`、`… exec docker compose logs --tail=200 web`。

- **测试账号**（cn-#157，给小程序审核员用）：在 m6 的部署目录对运行中的 web 容器执行 `scripts/cn/test-account.sh <web 容器名>`，手机号（142 号段）与密码从标准输入传入、取自 Roo 凭证库，不写进命令行、仓库或聊天。重跑即重设密码。

## 3. 与 m6 门禁错开

> **2026-12-25 起门禁默认不用 m6**（用户同意）：www.vsshop.cn 由 m6 提供，支付宝审核期间不能停。开发机 `~/.cache/shop-spi` 的 `gate-any.sh`、`remote-gate.sh` 跳过或拒绝 m6；确需使用时在命令前加 `SHOP_GATE_ALLOW_M6=1`，彻底还原用同目录的 `*.bak-20261224-m6off`。审核期间中国站部署避开北京时间 9:00–21:00。
> 同日在 m6 上关掉了“自动安装 macOS 更新”（前两次自动更新都在凌晨重启了机器），并放好 Colima 登录后自启（`com.yuanyuan.colima`，下次登录生效，未经真实重启验证）。m6 重启后先看网站，没恢复就运行 `colima start`。macOS 更新改为手动，审核结束后再装。每晚全量只在开发机上跑，不影响本站。

- **部署与门禁互斥**：env 文件的 `DEPLOY_GATE_LOCK=~/gate/lock` 让部署脚本在 m6 上取门禁通道同一把锁（mkdir 锁，陈旧判定相同），镜像构建与门禁不会同时跑。
- **门禁期间停掉中国站 staging**：门禁通道脚本 `~/.cache/shop-spi/remote-gate.sh`（开发机，仓库外）在 m6 上取到锁后 `docker stop` 全部 `shop-cn-staging-*` 容器，门禁结束（含失败）后 `docker start` 回来。门禁期间中国站 staging 不可用（约 25 分钟）。
- 门禁结束后容器按原样启动，不重新跑迁移与 site-init；数据在命名卷里不丢。

## 4. 现在能验证什么（C5-1a、C5-1b）

- 整套起得来、site-init 生效：买家站中文、人民币、站点设置 `country=CN`、`currency=CNY`；后台能登录。
- 手机号验证码（注册、短信登录、找回密码）：真实阿里云短信（cn-#105），会发到手机并计费，全站每天最多 100 条。AccessKey 在 m6 的 secrets 文件，存法见 `docs/runbook/cn-aliyun-sms.md`。
- 快递鸟（C5-1b）：连接 `kdniao-sf` 指向快递鸟模拟服务（按文档算法验签），打单出顺丰运单号、面单 PDF、取消、轨迹订阅；用控制接口推进轨迹，推送经网关到 `/webhooks/logistics/kdniao/kdniao-sf`，包裹轨迹随之更新（`/_mock/pushes` 看平台应答）。
- 下单 → 微信扫码付款 → 快递鸟打单签收 → 取消退款整链：`ssh m6 'cd ~/shop-deploy/cn-staging && python3 -u -' < scripts/demo/cn-site/payment-chain.py`（C5-1c1，记录 `docs/demos/cn-c5-1c1/`）。演示同时走一单支付宝电脑网站支付与退款（C5-1c2）。演示还为支付宝单之外的微信单申请个人抬头发票，确认收货后等定时任务 `invoice.issue` 经诺诺模拟服务开具（C5-1d，最多等 8 分钟）。
- 支付宝接的是正式环境（cn-#131）：付款通知经公网 `https://www.vsshop.cn/webhooks/payment/alipay/alipay-main` 进来，m6 要能访问 `openapi.alipay.com`。微信支付与微信登录也是正式（cn-#134），配置在 m6 的 `cn-staging.site-live.env`；部署前要把仓库站点文件的改动合进去，见 `docs/runbook/cn-wechatpay.md`「测试站使用正式微信支付」。跑整链演示脚本前两家都要临时换回模拟。
- 上面的整链演示脚本用随机手机号注册，并从短信模拟服务读验证码：跑之前必须把 `cn-staging.site.env` 的 `ALIYUN_SMS_*` 临时换回模拟值（地址 `http://aliyun-sms-mock:12121`、签名 `VS商城测试`、模板 `AUTH_OTP:SMS_000000001`，去掉两个 `_REF`）再部署，否则会真的给陌生号码发短信。
- 整链演示脚本里支付宝那一单也走模拟服务：跑之前把 `cn-staging.site.env` 的 `ALIPAY_*` 临时换回模拟值（网关 `http://alipay-mock:12123/gateway.do`、AppID `2021000000000001`、卖家 `2088000000000001`、通知 `http://gateway:8000/webhooks/payment/alipay/alipay-main`，去掉两个 `_REF`）再部署。切换前用模拟服务付的支付宝订单，切换后不能再查单和退款。

## 5. 回退与清理

- 停掉：`scripts/deploy-remote.sh cn-staging exec docker compose -p shop-cn-staging --profile app --profile cn-mocks stop`。
- 彻底删除（含数据卷，不可恢复，先问用户）：`… down -v`。

## 6. 接通运营提醒邮件（cn-#106、cn-#166）

**进度**：2026-12-31 经用户同意，下面第 1–4 步已完成，凭证是 IAM 用户 `shop-cn-ses-smtp`（只有发信权限），下次部署生效；第 5 步要等部署后做。这两个密钥还没登记到 MTL 配置中心，影子比对会提示不一致，切强制模式前要补。

部署前邮件只进 Mailpit。要让发货期限等运营提醒真的寄到收件邮箱，按下面做；改 m6 配置和重新部署前先请用户同意。

1. **切换前先看会发给谁**：接通后本站所有邮件都会真的发出。先在 Mailpit 看最近的收件人；有假地址（如 `….test`）的先处理，否则退信会影响与美国站共用的 SES 账号。
2. **凭证**：SES 控制台（us-east-1）→ SMTP settings 给中国站单独建一组 SMTP 凭证（要用户登录 AWS），存 Roo 出海空间凭证库，不发聊天。
3. **发件域名**：SES 目前只验证了 `vsgoods.com`，可以先用它发；要用 `vsshop.cn` 发，得先在 SES 验证该域名并在 Cloudflare 加记录。
4. **m6 的 `~/.config/yuanyuan/cn-staging.local.env`**：

   ```bash
   OPS_EMAIL=service@vsshop.cn
   MAIL_HOST=email-smtp.us-east-1.amazonaws.com
   MAIL_PORT=587
   MAIL_SMTP_AUTH=true
   MAIL_STARTTLS=true
   MAIL_FROM="VS 商城运营提醒 <no-reply@vsgoods.com>"
   ```

   `MAIL_USERNAME`、`MAIL_PASSWORD` 放 `cn-staging.secrets`。
   **发信读超时要加长**：m6 连 SES 的首个应答要 5.5–7 秒（2026-12-31 实测，原因未查明），超过程序缺省的 5 秒，邮件会全部超时失败。`SHOP_SITE_ENV_FILE` 指向的文件里要有 `SPRING_MAIL_PROPERTIES_MAIL_SMTP_TIMEOUT=15000`（2027-01-01 已加），改后要重新部署，只重启容器不生效。单独写脚本发测试邮件不走这个超时，验证要以网站自己发出的邮件为准。

5. 重新部署后，造一张快到期的测试发货单，确认收件邮箱收到且正文没有买家个人信息。
6. **回退**：删掉上面几行和两个凭证，重新部署，邮件回到 Mailpit。
