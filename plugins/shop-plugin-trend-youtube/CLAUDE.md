# shop-plugin-trend-youtube — YouTube 热度来源接入包

> 规格：选品页「热度信号来源」YouTube 行、「热度来源 SPI」；计划 `docs/plans/platform-spi-wave4.md` X1 步骤 3；设计变更 `docs/design-changes/platform-spi.md` #604–#606。

包 `trend-youtube`，提供方 `youtube`，包名 `com.yuanyuan.plugin.trendyoutube`，非关键，`spiRequires shop-spi-trend:[1.0,2.0)`。YouTube Data API v3（JDK HttpClient HTTP/1.1，私有 Jackson 3）。

- 能力 VERIFY + TIME_SERIES（不做广搜）：`verify` 每词 `search.list`（100 单位）+ `videos.list`（1 单位）→ VIDEO / COUNT 与 VIDEO / VIEWS；`series` 按周最多 4 周 → COUNT。单次最多 5 个关键词；合规 OFFICIAL_API，保留 30 天，须标注来源。
- 凭证 `apiKey`；连接参数 `base-url`（缺省 `https://www.googleapis.com/youtube/v3`，dev 指 trend-mock）、`timeout-ms`（缺省 10 秒）。连接 `youtube-main` 在 app `application.yml`。
- 错误：429 RATE_LIMITED；403 quotaExceeded / dailyLimitExceeded / rateLimitExceeded QUOTA_EXHAUSTED；401、403 其他、400 keyInvalid AUTH_FAILED；其余 4xx INVALID_REQUEST；5xx、超时、连接 RETRYABLE。key 在查询串里：日志与异常消息不写 URL。
- 测试：`YoutubeTrendSourceTckTest`（`TrendSourceProviderTck`，录制服务器 `tax.TaxStubServer`，四个场景都可模拟）、`YoutubeTrendSourceTest`（请求参数、单位、证据去个人信息、分类、key 不进消息）；app `SelectionSignalIntegrationTest` 从 zip 加载、对 trend-mock 容器。
- **待账号到位后复演**：YouTube API key 到位后 dev 跑一次采集，核对配额消耗与数据。
