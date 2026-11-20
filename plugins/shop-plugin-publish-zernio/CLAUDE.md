# shop-plugin-publish-zernio — Zernio 发布接入包（备用）

> 规格：引流页「聚合发布服务对比与选择」「发布 SPI 与排期发布」；计划 `docs/plans/platform-spi-wave4.md` G3（用户决定 G3-2：Ayrshare 主用、Zernio 备用）；设计变更 `docs/design-changes/platform-spi.md` #740 起。

包 `publish-zernio`，提供方 `zernio`，包名 `com.yuanyuan.plugin.publishzernio`，非关键，`spiRequires shop-spi-publish:[1.0,2.0)`。Zernio（原 Late）REST v1（JDK HttpClient HTTP/1.1，私有 Jackson 3）。

- 覆盖 PINTEREST、INSTAGRAM、FACEBOOK、TIKTOK；能力 METRICS、ACCOUNT_LINK、MULTI_PLATFORM（不声明 DELETE：已发布帖子要 unpublish，一期不做）。
- 发布 `POST /posts`（`publishNow`，账号 id = 授权得到的 Zernio 账号 `_id`），头 `Idempotency-Key` = 变体 id（同键成功后再发返回 200 与原帖；处理中 409 idempotency_conflict → UNKNOWN_OUTCOME）。published → Published；publishing 等 → Pending；failed / partial（207）→ Rejected（按 errorCategory）。
- 凭证 `apiKey`；连接参数 `base-url`（缺省 `https://zernio.com/api/v1`，dev 指 zernio-mock）、`timeout-ms`（缺省 20 秒）、`profile-id`（连接链接用）。连接 `zernio-main` 在 app `application.yml`。授权：`GET /connect/{platform}` 取 authUrl，回调带回账号；已连接 `GET /accounts`。令牌由 Zernio 保管，平台只存账号 `_id`。
- 错误：401 / 403 AUTH_FAILED；429 RATE_LIMITED（Retry-After）；402 QUOTA_EXHAUSTED；5xx RETRYABLE；连不上 notSent；发帖读超时 UNKNOWN_OUTCOME；404 account_not_found BUSINESS_REJECTED `ACCOUNT_NOT_LINKED`；409 重复内容 → Rejected DUPLICATE_CONTENT；其余 4xx Rejected FORMAT_INVALID。
- 测试：`ZernioPublisherTckTest`（`PublisherProviderTck`，`tax.TaxStubServer` + `ZernioStub`，七个场景都可模拟）、`ZernioPublisherTest`；app `GrowthPublishIntegrationTest` 从 zip 加载、对 zernio-mock 容器（主用失败时切到备用）。
- **待账号到位后复演**：Pinterest board / Facebook 主页选择步骤、`platformSpecificData` 里 Pinterest 链接与标题的字段名、TikTok 草稿（`tiktokSettings`）；各平台测试账号各发一条核对回执与指标；上线前与 Ayrshare 两周对比试用。
