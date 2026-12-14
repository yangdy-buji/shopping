# shop-plugin-trend-youtube — YouTube 热度来源

| 项 | 值 |
|---|---|
| 包 code | `trend-youtube` |
| 提供方 | `youtube`（也是选品来源编码） |
| 契约 | `shop-spi-trend` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
智能选品的热度信号来源之一：用 YouTube Data API v3 对关键词做验证（视频数、播放量）与按周时间序列（最多 4 周），不做广搜。单次最多 5 个关键词。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `trend.providers: [youtube]`，连接 `youtube-main`。中国站、B2B 站不绑定 |
| 功能开关 | **`selection.enabled`**（智能选品总开关，缺省关）：关闭时采集任务跳过 |
| 来源启用 | 表 `sel_source_config` 里 `youtube` 一行由平台启动时补登，缺省**停用**；须在后台选品来源配置里启用，启用时要勾选合规确认 |
| 凭证 | `apiKey` → `SHOP_SECRET_<环境>_YOUTUBE_API_KEY`（缺省引用 `secret:<环境>/youtube/api-key`，可用 `YOUTUBE_API_KEY_REF` 改） |
| 参数 | `YOUTUBE_BASE_URL`（缺省 `https://www.googleapis.com/youtube/v3`，dev / staging 指 trend-mock）、`YOUTUBE_TIMEOUT_MS`（10000）、`YOUTUBE_ENVIRONMENT`（缺省 `SANDBOX`） |
| 配额 | 每天 10,000 单位；每个关键词验证约 101 单位（search.list 100 + videos.list 1） |

## 未启用或不可用时
包被停用、加载失败或 YouTube 不可用时，当天只少这一个来源，选品其他来源照常。

## 参考
- 实现细节：[`CLAUDE.md`](CLAUDE.md)
