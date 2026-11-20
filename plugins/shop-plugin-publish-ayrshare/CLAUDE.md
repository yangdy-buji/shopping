# shop-plugin-publish-ayrshare — Ayrshare 发布接入包（主用）

> 规格：引流页「聚合发布服务对比与选择」「发布 SPI 与排期发布」；计划 `docs/plans/platform-spi-wave4.md` G3（用户决定 G3-2：Ayrshare 主用、Zernio 备用）；设计变更 `docs/design-changes/platform-spi.md` #740 起。

包 `publish-ayrshare`，提供方 `ayrshare`，包名 `com.yuanyuan.plugin.publishayrshare`，非关键，`spiRequires shop-spi-publish:[1.0,2.0)`。Ayrshare REST（JDK HttpClient HTTP/1.1，私有 Jackson 3）。

- 覆盖 PINTEREST、INSTAGRAM、FACEBOOK、TIKTOK；能力 METRICS、DELETE、ACCOUNT_LINK、MULTI_PLATFORM、DRAFT_TO_INBOX。
- 发布「先查后发」：`GET /history` 按 notes `pv:<变体 id>` 找之前的尝试（成功 / 处理中直接返回），否则 `POST /post`（`idempotencyKey` = 变体 id + `.n`，n = 同键已失败次数；Ayrshare 的幂等键失败后也不能再用）。TikTok 首次 `pending` → Pending，`status` 轮询。
- 凭证 `apiKey`（必填）、`profileKey`（可空，Business 档以上）；连接参数 `base-url`（缺省 `https://api.ayrshare.com/api`，dev 指 ayrshare-mock）、`timeout-ms`（缺省 20 秒）、`connect-url`（Premium 档在 Ayrshare 后台连接账号，缺省后台社媒账号页；dev 指 ayrshare-mock 的假授权页）。连接 `ayrshare-main` 在 app `application.yml`。账号引用 = 平台名；令牌由 Ayrshare 保管，平台不存。
- 错误：401 / 403 AUTH_FAILED；429 RATE_LIMITED（code 106 月度额度 QUOTA_EXHAUSTED）；5xx RETRYABLE；连不上 notSent；发帖读超时 UNKNOWN_OUTCOME；code 156 BUSINESS_REJECTED `ACCOUNT_NOT_LINKED`（growth 换备用）；107 / 110 / 137 重复内容、138 / 182 媒体、其余 4xx 内容被拒 → `Rejected`。日志与异常不写请求头与正文。
- 测试：`AyrsharePublisherTckTest`（`PublisherProviderTck`，录制服务器 `tax.TaxStubServer` + `AyrshareStub`，七个场景都可模拟）、`AyrsharePublisherTest`（请求形态、先查后发、键后缀、指标换算、账号同步与连接链接）；app `GrowthPublishIntegrationTest` 从 zip 加载、对 ayrshare-mock 容器。
- **待账号到位后复演**：重复 idempotencyKey 的真实返回码（模拟服务用 186）、`/history` 是否带回 notes、`tikTokOptions` 草稿字段名、Premium 档能否不经 Profile-Key 列出账号；各平台测试账号各发一条核对回执与指标。
