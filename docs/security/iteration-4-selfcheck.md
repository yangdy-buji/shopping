# 迭代 4 安全自查（切片 2：支付加固与安全）

日期：2026-11-02　范围：非功能与安全基线 §10“上线前按清单自查一遍”“外部测试：OWASP ZAP 自动扫描 + 人工复核”、API 与鉴权规范 §7–§10。
本自查不能替代上线前的第三方轻量渗透测试（基线 §10，外部条件）。

## 1. 方法

| 手段 | 内容 | 位置 |
| --- | --- | --- |
| 依赖与配置扫描 | trivy fs：Maven / npm 锁文件、Dockerfile 配置；HIGH / CRITICAL 且已有修复版本阻断 | CI `dependency-scan`；本地 `scripts/security/trivy-scan.sh fs` |
| 镜像扫描 | trivy image：shop-app、shop-buyer-web、shop-admin-web 的系统包与应用依赖 | CI `image-scan`；本地 `scripts/security/trivy-scan.sh image <镜像>` |
| 渗透自查回归测试 | Testcontainers 集成测试，真实 HTTP | `app/.../SecuritySelfCheckIntegrationTest` 及下表列出的既有测试 |
| ZAP 基线扫描 | 爬取 + 被动规则（不发攻击载荷）：dev 买家站与管理后台的只读页面；本地临时启动的后端（独立 MySQL / Redis 容器，按 OpenAPI buyer 分组，safe 模式） | `scripts/security/zap-baseline.sh`（拒绝 staging 目标） |
| SAST / 密钥 | Semgrep CE、gitleaks（既有，未改动） | `.github/workflows/semgrep.yml`、CI `secrets-scan` |

未对 staging 做任何主动扫描；dev 只做基线（被动）扫描。

## 2. 自查清单与结果

| # | 项目 | 结论 | 回归测试 |
| --- | --- | --- | --- |
| 1 | webhook 空密钥一律拒绝（/webhooks/stripe、/webhooks/logistics/{provider}、/webhooks/support/{provider}） | 通过：三个渠道密钥为空时（含攻击者按空密钥伪造签名）均 400、不落收件箱 | `SecuritySelfCheckIntegrationTest#webhooksWithBlankSecretsAreRejected`；单测 `StripePaymentProviderTest`、`EasyPostSignatureTest`、`StubSupportProviderTest` |
| 2 | 签名错误拒绝 | 通过（三个渠道 400） | `PaymentFlowIntegrationTest#webhookReplayIsIdempotentAndBadSignatureIs400`、`FulfillmentFlowIntegrationTest`（错签 400）、`CsFlowIntegrationTest`（错签名 400） |
| 3 | 重放：同事件重复投递幂等 | 通过（收件箱唯一键，返回 DUPLICATE，业务只处理一次）；拒付与欺诈预警另按渠道拒付号 / 预警号去重 | 同上；`DisputeChainIntegrationTest`（拒付重放 DUPLICATE、欺诈预警同一预警号不同事件只处理一次） |
| 4 | 重放：过期时间戳拒绝 | Stripe（容忍 300 秒）与客服工具（时间窗）通过；EasyPost v1 签名不含时间戳，见未修 U-01 | `PaymentFlowIntegrationTest`（过期 400）、`CsFlowIntegrationTest`（过期时间戳 400） |
| 5 | CSRF 豁免的客服工具侧栏只接受合法签名 | 通过：无签名 / 空密钥签名 401；豁免只精确匹配 `/api/admin/v1/cs/tool-sidebar/{provider}`，附加路径段或编码斜杠仍校验 CSRF | `CsFlowIntegrationTest`（无签名 401）、`SecuritySelfCheckIntegrationTest#csrfExemptionIsExact`、`CsrfFilterTest` |
| 6 | 预签名上传：类型、大小、路径不可越界 | 商品图片与售后凭证：类型白名单、大小上限、对象键由服务端生成并签进 URL（Content-Type、Content-Length）。发现：申请售后时提交的凭证键未校验，已修 S-03 | `EvidenceKeysTest` |
| 7 | 管理员 TOTP：重放 | 通过：同一步长的验证码只接受一次 | `SecuritySelfCheckIntegrationTest#adminTotpReplaySessionFixationAndBruteForce` |
| 8 | 管理员 TOTP：暴力尝试限流 | 通过：同一邮箱 15 分钟 10 次、同一 IP 50 次，超过即 429（正确凭据也拒绝）；注册令牌一次性。按 IP 的限额原可被伪造来源头绕过（U-02），已修 S-08 | 同上；`RiskIntegrationTest#spoofedForwardedHeadersCannotChangeTheClientIp`、`TrustedProxyFilterTest` |
| 9 | 会话固定 | 通过：登录时轮换会话 id；客户端预置的会话 id 不被采用 | 同上；`AccountFlowIntegrationTest`（买家登录轮换） |
| 10 | 越权：买家访问他人订单 / 售后 / 工单 / 地址 | 通过：统一 404（不区分无权与不存在），写操作同样拒绝 | `SecuritySelfCheckIntegrationTest#buyersCannotReachOtherBuyersResourcesAndLogsHaveNoPii`、`TradeFlowIntegrationTest`（订单只能看自己的） |
| 11 | 越权：后台无权限点访问 | 通过：未声明权限的接口默认拒绝，无权限 403、未登录 401，买家会话不通用 | `AccountFlowIntegrationTest#staffLoginRequiresTotpAndPermissionsAreEnforced`、`ArchitectureRulesTest`、`DisputeChainIntegrationTest`（接受拒付同一人复核 403） |
| 12 | 敏感响应头（HSTS、CSP 等） | 发现 3 项，已修 S-02、S-04、S-06；买家站非支付页 CSP 范围见 U-03 | `SecurityHeadersFilterTest`、`SecuritySelfCheckIntegrationTest#apiResponsesCarrySecurityHeaders`、`proxy.test.ts`；admin-web 镜像实测（第 5 节） |
| 13 | 日志无 PII 抽查 | 通过：登录、建地址、咨询（正文含电话）、越权尝试全过程的日志不含邮箱、电话、街道明文 | `SecuritySelfCheckIntegrationTest`（OutputCapture 断言）；既有 `PiiMaskerTest` / `PiiLogValueMaskerTest` |
| 14 | 依赖与镜像漏洞 | fs 无高危；镜像发现 3 项，已修 S-01、S-07 | CI `dependency-scan` / `image-scan` |

## 3. 发现清单

### 已修

| # | 发现 | 严重程度 | 修复 | 提交 |
| --- | --- | --- | --- | --- |
| S-01 | admin-web 镜像以 root 运行 nginx（trivy AVD-DS-0002） | 高（配置） | `USER nginx`，监听 8080，网关改转发 `admin-web:8080` | fix(admin-web): nginx 以非 root 运行… |
| S-02 | admin-web 的 X-Frame-Options、CSP 等安全头实际未下发：nginx 的 `add_header` 在 location 内出现即不再继承 server 级配置（两个 location 都有 Cache-Control） | 中 | 安全头抽成 `security-headers.conf`，每个 location include；补 HSTS、Permissions-Policy、`server_tokens off` | 同上 |
| S-03 | 买家申请 / 修改售后时提交的凭证文件键原样保存，后台按 publicUrl 展示：可引用他人凭证或任意对象键 | 中 | web-buyer 只接受本接口为当前买家签发的格式 `aftersale/年/月/{买家 id}-{uuid}.{jpg,png,webp,mp4}`，最多 9 个 | fix(web-buyer): 售后凭证文件键… |
| S-04 | 后端接口响应没有任何安全头（只靠 dev 网关补一部分，直连后端或换前置代理即丢失） | 中 | `SecurityHeadersFilter`：/api、/open、/webhooks、/skills、/v3/api-docs 统一下发 nosniff、X-Frame-Options、frame-ancestors、Referrer-Policy、CORP，HTTPS 时 HSTS | fix(common): 接口响应统一下发安全头… |
| S-05 | 编辑地址缺 `verified` / `isDefault` 时空指针 500（日志打印堆栈） | 低 | 缺省按 false | fix(web-buyer): 编辑地址缺… |
| S-06 | ZAP：买家站缺 Permissions-Policy（10063）；网关 Server 头泄露 nginx 版本（10036） | 低 | buyer-web 全站 Permissions-Policy（Payment Request 只给本站与 Stripe，钱包支付需要）；网关 `server_tokens off` | fix(buyer-web): 全站下发 Permissions-Policy… |
| S-07 | 镜像高危漏洞：buyer-web 运行期镜像自带 npm（内置 undici 6.28.0、brace-expansion 5.0.9，HIGH ×6）；admin-web 基础镜像 brotli-libs（CRITICAL）、curl（HIGH） | 高 | buyer-web 删除运行期不需要的 npm / corepack 并 `apk upgrade`；admin-web `apk upgrade`；复扫三个镜像均为 0 | fix(frontend): 镜像去掉运行期不需要的 npm… |
| S-08 | 来源 IP 信任任意 X-Forwarded-For 最左值（原 U-02） | 中 | common `TrustedProxyFilter`：只采信可信代理的转发头，取最右侧不可信地址，丢弃 Forwarded；网关以 `$remote_addr` 覆盖 X-Forwarded-For（变更 iteration-4 #120） | fix(common): 来源 IP 只信任已知代理 |
| S-09 | 售后凭证公开读（原 U-04） | 中 | 桶策略只匿名读 product/*，启动时幂等收紧旧策略；凭证展示改为 10 分钟内的签名 GET（变更 iteration-4 #121） | fix(aftersale): 售后凭证私有化… |

### 未修（原因与建议）

| # | 发现 | 严重程度 | 未修原因 | 建议 |
| --- | --- | --- | --- | --- |
| U-01 | EasyPost webhook v1 签名（X-Hmac-Signature）不含时间戳，截获的合法请求可在任意时间重放 | 低 | 设计（API 规范 §10）对 EasyPost 只要求“事件 ID 去重”；v2 签名（X-Hmac-Signature-V2 + X-Timestamp）未核实（迭代 3 记录）。缓解：收件箱按事件 ID 去重、轨迹状态只向前推进 | EasyPost 测试 key 到位后核实 v2 签名并启用时间窗（外部条件） |
| U-02（已修，见 S-08） | `server.forward-headers-strategy: framework` 信任任意来源的 X-Forwarded-For 最左值：按 IP 的限流（管理员登录 50 次 / 15 分钟、验证码发送）与 IP 黑名单可被伪造来源头绕过（按邮箱 / 账号的限额不受影响） | 中 | 改为只信任受控代理（Tomcat RemoteIpValve + internal-proxies，或网关覆盖而非追加 X-Forwarded-For）会同时改变重定向地址的 Host / 端口推导（dev / staging 网关端口映射、OIDC 回调），需要在 dev / staging 验证，本切片不能部署；RiskIntegrationTest 也依赖伪造来源头模拟不同 IP | 协调人决定后单独切片：网关 `proxy_set_header X-Forwarded-For $remote_addr`（覆盖）+ 后端只信任网关 / ALB 网段，补回归测试，并在 dev 验证 OIDC 回调与重定向 |
| U-03 | 买家站非支付页的 CSP 只有 `frame-ancestors 'none'`（ZAP 10038 / 10055） | 低 | 设计（买家端前端架构 §5）只对结算与支付路由要求严格 CSP；全站 nonce CSP 需要改造所有页面的脚本加载与第三方（同意层、GA4，切片 4 进行中） | 切片 4 同意层与 GA4 定稿后，评估全站 `default-src 'self'` + report-only 先行 |
| U-04（已修，见 S-09） | 售后凭证存放在公开读的对象存储桶，按 publicUrl 展示（URL 含随机 UUID，不可枚举，但拿到链接即可访问） | 中 | 涉及对象存储桶策略与售后、后台展示改为预签名 GET，属存储设计变更，需用户确认 | 凭证改私有桶 + 后台 / 买家详情按需签发短时预签名 GET |
| U-05 | XSRF-TOKEN Cookie 无 HttpOnly（ZAP 10010） | 信息 | 设计如此：双提交令牌要求前端可读（API 规范 §7），会话 Cookie 均为 HttpOnly | 无 |
| U-06 | Cross-Origin-Embedder-Policy 未设置（ZAP 90004） | 信息 | 启用 COEP require-corp 会阻断 Stripe 的 iframe 与第三方资源 | 不启用 |

## 4. 依赖与镜像扫描结果（2026-11-02，trivy 0.67.2）

| 目标 | 修复前 | 修复后 |
| --- | --- | --- |
| fs（Maven 26 个 pom、frontend/package-lock.json、4 个 Dockerfile） | 漏洞 0；配置 1（admin-web 以 root 运行） | 0 |
| shop-app 镜像（dev 当前 main 构建） | 0 | 0 |
| shop-buyer-web 镜像 | HIGH 6（镜像自带 npm 的 undici、brace-expansion） | 0 |
| shop-admin-web 镜像 | CRITICAL 1（brotli-libs）、HIGH 2（curl） | 0 |

`.trivyignore` 当前为空；新增忽略须写理由、影响评估、负责人与复核日期。

## 5. ZAP 基线扫描结果（ghcr.io/zaproxy/zaproxy:stable，`owasp/zap2docker-*` 已停止维护）

| 目标 | FAIL | WARN（规则 id） | 处理 |
| --- | --- | --- | --- |
| dev 买家站 http://localhost:8000（main 版本，只读页面，爬取 2 分钟） | 0 | 10036 Server 版本泄露；10038 CSP 未设置（sitemap.xml 404 页）；10049 不可缓存内容（信息）；10055 CSP 缺少无回退指令；10063 Permissions-Policy 未设置；90004 COEP | 10036、10063 已修 S-06；10038 / 10055 见 U-03；90004 见 U-06；10049 为个性化页面 no-store，预期 |
| dev 管理后台 http://localhost:8001（main 版本，登录页） | 0 | 10027 可疑注释（构建产物中的第三方库注释）；10036；10038 CSP 未设置；10049；10063；10096 时间戳（构建产物）；10109 现代 Web 应用（信息）；90004 | 10038 / 10063 / 10036 即 S-02、S-06（main 尚未包含修复；本分支镜像实测已下发全部安全头）；其余为信息类 |
| 本地临时后端（本分支 jar + 独立 MySQL / Redis 容器，OpenAPI buyer 分组，safe 模式） | 0 | 10010 Cookie 无 HttpOnly（XSRF-TOKEN）；10021 / 90004 各 1 条（/v3/api-docs 文档响应） | 10010 见 U-05；文档响应已纳入 S-04 的过滤器 |

报告原文在执行机的 `target/security/zap/`（不入库）。合并部署后由协调人在 dev 复跑 `scripts/security/zap-baseline.sh http://host.docker.internal:8000` 与 `:8001`，预期 10036、10063 消失，管理后台 10038 消失。

## 6. 需要在 dev 上确认的事项（协调人执行）

- admin-web 改为 8080 监听、网关同步改为 `admin-web:8080`（同一次部署生效）：部署后访问 dev 管理后台登录页 200，响应带 X-Frame-Options / CSP / HSTS。
- 后端接口响应带安全头：`curl -sI http://localhost:8000/api/buyer/v1/auth/providers`。
- 复跑 ZAP 基线（见第 5 节），结果追加到本文。

## 7. 上线前收尾 A（U-02、U-04 修复后）需要在 dev / staging 确认的事项（协调人执行）

- 网关配置（proxy.inc）随部署生效：dev 8000 / 8001、staging 9000 / 9001 的 `/.well-known/agent-skills.json` 与 `/llms.txt` 里的基址带正确端口；社交登录跳转与回调正常；管理后台登录后不被重定向到错误端口。
- 宿主机带伪造头访问：`curl -s -X POST -H 'X-Forwarded-For: 1.2.3.4' …/api/buyer/v1/auth/otp/send` 与 `-H 'Forwarded: for=1.2.3.4'`，风控判定记录（risk_decision）与审计（operation_log.ip）中的 IP 不是 1.2.3.4。
- MinIO：匿名 `curl -I http://localhost:9100/<bucket>/aftersale/<旧对象>` 返回 403，`product/` 下的图片仍为 200（staging 端口 19100）。
- 后台售后详情的凭证链接能打开（图片与 mp4），10 分钟后链接失效，重新打开详情可再次访问。
- 部署前：`docker network inspect` 查看 compose 项目 shop 与 shop-staging 的网络子网，须落在默认可信网段（172.16.0.0/12、192.168.0.0/16）内；不在则所有请求的来源 IP 都会变成网关地址（不报错），需设置 TRUSTED_PROXIES。
- 部署前：列出 dev / staging MinIO 桶的顶层前缀；除 `product/`、`aftersale/` 以外的前缀部署后匿名读将变为 403（当前代码只写这两个前缀）。
- 网关 proxy.inc 与后端须同一次部署生效（只更新后端时网关仍追加 X-Forwarded-For，dev 上伪造左侧值可被当成客户端）。
- 强制退款复核阈值 `aftersale.force-refund-review-threshold` 目前没有后台系统设置页可改（系统设置页未实现），调整需改 sys_config 表（30 秒内生效）。
