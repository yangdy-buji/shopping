# 蓝绿发布（生产单机，不停服）

依据：方案文档“蓝绿发布架构升级方案”（2026-12-18，handoff 第 23 条）。生产 `deploy/env/prod.env` 设 `DEPLOY_STRATEGY=bluegreen`；
`DEPLOY_STRATEGY=recreate` 回到原地重建（发版期间买家站中断约 3 分钟）。dev / staging 不受影响。

## 1. 结构

| 位置 | 内容 | 份数 |
| --- | --- | --- |
| 主项目 `shop-prod` | MySQL、Redis、OpenSearch、MinIO、migrate、worker、网关、lgtm / alloy | 1 |
| 颜色项目 `shop-prod-blue` / `shop-prod-green`（`deploy/compose.color.yaml`） | web、buyer-web、admin-web | 平时 1 个颜色在线；发版时两个颜色同时在 |

- 颜色项目加入主项目网络（外部网络 `shop-prod_default`），别名 `web-{颜色}`、`buyer-web-{颜色}`、`admin-web-{颜色}`；服务名仍是 web 等，
  alloy 的 `job="web"` 与告警规则不变。
- 网关常驻，上游名的后缀来自挂载目录 `GATEWAY_COLOR_DIR`（缺省 `~/.config/yuanyuan/shop-prod.gateway-color/color.conf`）里的两个 map：
  `$shop_sfx`（当前颜色）与 `$shop_prev_sfx`（上一个颜色）。切流 = 部署脚本原子替换 color.conf + `nginx -s reload`，不重建网关、
  已有连接由旧 worker 进程处理完。dev / staging 挂仓库里的 `deploy/docker/nginx/color-none`（后缀为空）。
- 预览：color.conf 里临时加一条“请求头 `X-Shop-Preview` 等于本次随机令牌 → 待命颜色”，部署脚本带这个头对待命颜色跑就绪探针与只读冒烟；
  令牌每次发版随机生成，切流时删掉。
- 排空：切流后上一个颜色保留 `BLUE_GREEN_DRAIN_SECONDS`（缺省 900 秒）。这期间买家站 `/_next/static/`、后台 `/assets/` 在当前颜色 404
  时回落到上一个颜色（已打开旧页面的浏览器还在要旧构建的文件）；之后后台任务 `--finish-drain` 停掉上一个颜色（容器保留、不删除）。
- 状态文件 `~/.config/yuanyuan/shop-prod.color`：`<当前颜色> <切换时间>`；排空日志 `~/.config/yuanyuan/shop-prod.drain.log`。
- 内存：t4g.xlarge 16 GB。两个颜色同时在时多一套 web（2 GB 上限）+ buyer-web（1 GB）+ admin-web（128 MB）。

## 2. 发版（`scripts/deploy-prod.sh --sha <sha>`，命令不变）

1. 预检、迁移前向兼容检查、拉镜像、依赖、**迁移**（旧颜色继续服务；迁移失败即停止，线上不变）、可观测性。
2. 待命颜色 `up --force-recreate --wait`（web 健康检查通过、两个前端起来）；失败 → 停掉待命颜色，线上不变。
3. 网关首次启用蓝绿或前端端口变化时重建一次（几秒），否则只 reload；写预览令牌，经网关对待命颜色跑 `/healthz` 与只读冒烟；失败 → 不切流。
4. 切流（color.conf + reload），写状态文件，本机冒烟；失败 → 自动切回上一个颜色。
5. 替换 worker（后台任务暂停 2–3 分钟，买家无感）；第一次从原地重建切过来时删除主项目里的旧 web / buyer-web / admin-web。
6. 安排排空，记录版本、清理旧镜像。

## 3. 回滚

- **排空期内**（缺省切流后 15 分钟）：`scripts/deploy-prod.sh --rollback <N−1>`。上一个颜色还在跑同一版本，脚本直接复用：预览冒烟后切回，几秒完成。
- **排空期后**：同一命令。脚本在待命颜色起 N−1（约 2–3 分钟），预览冒烟后切流，全程不停服。
- 都不回滚数据库：依赖第 4 节的兼容规则。worker 同样换回 N−1。

## 4. 新旧版本同时在线的兼容规则（在 release.md 第 2 节之上）

1. 迁移在旧版本服务时执行：大表 DDL 用在线方式（`ALGORITHM=INSTANT` 或 `INPLACE, LOCK=NONE`）；大批量回填放 worker 任务分批，不放 Flyway。
2. 新枚举值、新状态分两次发版：先发“读得懂”，再发“会写”；或用功能开关控制写入，切流稳定后再开。
3. 事件也算 schema：`event_publication` 存事件类名与监听器名，改名或删字段按删列处理（先加新、下次发版再删旧）。
4. Redis 里的值只加不删：会话里的 `SessionPrincipal`（Java 序列化，`serialVersionUID = 1`）只能加字段；幂等键、缓存同理。
5. 搜索索引 mapping 变更沿用 `item_v*` 双写 + 别名切换，不用改。

## 5. 故障处理

| 现象 | 处理 |
| --- | --- |
| 部署脚本报“待命颜色启动失败” | 线上不受影响。`docker compose -p shop-prod-<颜色> logs --tail=200 web buyer-web` 看原因，修好后重新发版 |
| “预览冒烟失败” | 同上；待命颜色已停 |
| “切流后冒烟失败：切回” | 已自动切回；看新版本日志。若上一个颜色已不在（首次部署），按 release.md 第 5 节处理 |
| 想立刻停掉排空中的旧颜色 | `scripts/deploy-prod.sh --finish-drain <旧颜色> <状态文件里的切换时间>` |
| 网关 502 且颜色文件可疑 | `cat ~/.config/yuanyuan/shop-prod.gateway-color/color.conf`，`docker compose -p shop-prod ps`、`docker ps --filter name=shop-prod-` 核对颜色；必要时把当前颜色写对后 `docker compose exec gateway nginx -s reload` |
| 想退回原地重建 | `DEPLOY_STRATEGY=recreate`：注意主项目会重新起 web 等，网关要按 color-none 重建（`up -d --force-recreate gateway`，GATEWAY_COLOR_DIR 不设），再 `docker compose -p shop-prod-blue down`、`-p shop-prod-green down` |

## 6. 已知限制

- **从原地重建第一次切到蓝绿**：颜色项目的 web 也带服务名别名 `web`，旧网关（上游写 `web`）会把一部分请求转给还没就绪的新颜色；
  随后网关重建一次（约 1 秒）。验证机实测这一次有 23 个非 200（7 个 `/healthz` 503 + 约 0.6 秒连接失败）。只发生一次；
  新主机直接用蓝绿首次部署没有这个问题。网关与颜色内部调用一律用带颜色的名字，不要再新增直接用 `web` 的地方。
- 发版与排空互斥：发版一开始就让之前安排的排空失效（改写状态文件的切换时间），并与 `--finish-drain` 共用一把 flock
  （`~/.config/yuanyuan/shop-prod.bluegreen.lock`），排空到期时不会停掉正在启动或刚复用的颜色。
- 买家站页面缓存（ISR）只通知同颜色的 buyer-web；另一颜色在排空期内最多 60 秒旧内容。

## 7. 验证机实测（2026-12-18，t4g.xlarge，shop-verify-bg）

探测：主机上每 0.2 秒按域名经本机网关请求 www `/`、`/healthz`、`/api/buyer/v1/catalog/home` 与 admin `/`。

| 步骤 | 耗时 | 请求数 | 非 200 | 内存峰值（共 15.4 GB，swap 0） |
| --- | --- | --- | --- | --- |
| 首次从原地重建切到蓝绿 | 182 秒 | 4160 | 23（见第 6 节） | 8.7 GB |
| 同一提交再发版（blue → green） | 188 秒 | 4264 | 0 | 8.8 GB |
| 排空期内回滚（复用 blue） | 11 秒 | 716 | 0 | 8.5 GB |
| 排空结束、停掉 green | – | 3376 | 0 | 8.8 GB |
| 排空后回滚到上一版本（起待命颜色） | 84 秒 | 2168 | 0 | 8.9 GB |
| 再发回新版本（复用） | 121 秒 | 2924 | 0 | 10.1 GB |

| 修复后复测：完整发版（blue → green） | 179 秒 | 4084 | 0 | 9.2 GB |
| 发版启动期间正赶上排空到期（green → blue） | 180 秒 | 4108 | 0 | 10.1 GB |
| 发版期间 4 个买家并行循环下单（blue → green） | 282 秒 | 6160 | 0 | 9.2 GB |

排空期内只有上一颜色才有的静态文件经回落取到（200），不存在的文件仍 404。发现并已修：上一次排空到期正赶上发版时会停掉正在启动的
待命颜色（发版失败、线上不受影响）；修复后复测排空任务等发版结束才判断，旧颜色保持原样。切流期间 852 轮“加购 → 结算 → 提交 → 取消”
（写请求 3420 次）全部成功，切到另一颜色后登录状态仍在；切流后约 5 秒内写请求变慢（取消最长 2.4 秒，平时中位数 0.34 秒），推测是新颜色
未预热。未测：带数据库迁移的新旧并存、支付成功与支付回调、公网（Cloudflare Access 后）页面。

## 8. 中国站

中国站同样用蓝绿：`scripts/deploy-prod.sh --profile cn`（环境文件 `deploy/env/cn-prod.env`，`DEPLOY_STRATEGY=bluegreen`）。
与美国站的差别：

- 迁移之后、待命颜色启动之前执行站点初始化 `scripts/cn/init-site.sh`（幂等，失败则中止，线上不受影响）。
- 买家接口有 Host 白名单（`SITE_HOSTS`，cn-#4）。买家站服务端渲染直连 `web-blue:8080` / `web-green:8080`，两个都必须在
  白名单里（`cn-prod.site.env` 已加；预检检查，缺了拒绝部署），否则切到该颜色后首页 421。
- 买家站镜像按语言区分：`shop-buyer-web-prod-zh-cn`（彩排 `-rehearsal-zh-cn`），镜像名统一在 `scripts/lib/prod-images.sh`；
  构建与传输加 `PROD_ENV_FILE=deploy/env/cn-prod.env`。
- 中国站正式凭证的预检还没定义（生产主机未建），目前只支持彩排：`PROD_REHEARSAL=1`，站点配置用 `deploy/env/cn-rehearsal.site.env`，
  微信支付、支付宝、快递鸟、诺诺、阿里云短信全部走模拟服务（随主项目运行，回调直连 `web:8080`）。模拟服务起来后观察 10 秒，
  在重启的（如私钥格式不对）部署即失败。
- 彩排的已知限制：模拟服务的回调地址 `web:8080` 在排空期内解析到两个颜色，新颜色未就绪时连接会被拒绝、由模拟服务重试。
  真实渠道的回调经 Cloudflare 与网关进来，只到当前颜色，没有这个问题。

验证机实测（2026-12-18，shop-verify-bg，t4g.xlarge，提交 07bde0495532，渠道全部模拟）：

| 步骤 | 耗时 | 请求数 | 非 200 | 内存峰值 |
| --- | --- | --- | --- | --- |
| 首次部署（之前没有站点） | 290 秒 | 6300 | 网关起来前全部连不上（正常） | 5.7 GB |
| 发版 blue → green | 241 秒 | 5332 | 0 | 8.8 GB |
| 发版 green → blue，同时 4 个买家循环下单 | 489 秒 | 10280 | 0 | 9.5 GB |
| 排空期内回滚 | 11 秒 | 728 | 0 | 9.9 GB |

首页为中文；不在白名单的 Host 返回 421。付款、退款、发货、开票演示链 40 / 40；发版期间成交 775 单，付款回调全部送达。
发现并已修：Ubuntu 24.04 上生成的模拟支付私钥不是 PKCS#8（模拟服务反复重启，部署却报成功）；付款后立刻取消、发货单还没生成时
按“拦截失败”关掉售后（不退款又照常发货，789 笔取消中 6 笔，应用原有缺陷，发版时新容器刚起、机器忙更容易碰到）。
未测：真实中国渠道、带数据库迁移的发版、不同版本之间的发版、公网访问。

