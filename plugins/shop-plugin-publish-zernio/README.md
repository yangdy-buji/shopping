# shop-plugin-publish-zernio — Zernio 社媒发布（备用）

| 项 | 值 |
|---|---|
| 包 code | `publish-zernio` |
| 提供方 | `zernio` |
| 契约 | `shop-spi-publish` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
引流模块的社媒自动发布备用通道（Zernio，原 Late）：发帖到 Pinterest、Instagram、Facebook、TikTok，取指标，经授权链接连接账号。用 `Idempotency-Key` 防重复发帖。不支持删除已发布的帖子。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `publish.providers: [ayrshare, zernio]`，排第二即备用；连接 `zernio-main`。中国站、B2B 站不绑定 |
| 何时被调用 | 主用 Ayrshare 没连接账号、鉴权失败、限流或请求没发出时 |
| 功能开关 | 同主用：`growth.enabled` + `growth.publish` + `growth.publish.<平台>`，缺省全关 |
| 凭证 | `apiKey` → `SHOP_SECRET_<环境>_PUBLISH_ZERNIO_API_KEY`（缺省引用 `secret:<环境>/publish/zernio/api-key`，可用 `ZERNIO_API_KEY_REF` 改） |
| 参数 | `ZERNIO_BASE_URL`（缺省 `https://zernio.com/api/v1`，dev / staging 指 zernio-mock）、`ZERNIO_PROFILE_ID`（连接链接用）、`ZERNIO_TIMEOUT_MS`（20000）、`ZERNIO_ENVIRONMENT`（缺省 `SANDBOX`） |
| 外部前提 | 经 Zernio 授权链接连接好社媒账号（平台只存 Zernio 账号 `_id`） |

## 未启用或不可用时
包被停用或加载失败时只是少了备用通道，主用 Ayrshare 照常发布。

## 参考
- 实现细节与待真实账号复演的事项：[`CLAUDE.md`](CLAUDE.md)
