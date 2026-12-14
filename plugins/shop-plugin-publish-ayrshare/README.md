# shop-plugin-publish-ayrshare — Ayrshare 社媒发布（主用）

| 项 | 值 |
|---|---|
| 包 code | `publish-ayrshare` |
| 提供方 | `ayrshare` |
| 契约 | `shop-spi-publish` `[1.0,2.0)` |
| 关键包 | 否 |

## 作用
引流模块的社媒自动发布主用通道：经 Ayrshare 发帖到 Pinterest、Instagram、Facebook、TikTok，取指标、删帖、账号连接。发布“先查后发”（按 notes 找之前的尝试），避免重复发帖。社媒账号令牌由 Ayrshare 保管，平台不存。

## 启用条件
| 条件 | 说明 |
|---|---|
| 站点 / 身份 | 美国站：`vsmall.2c` 的 `publish.providers: [ayrshare, zernio]`（顺序即主备），连接 `ayrshare-main`。中国站、B2B 站不绑定 |
| 功能开关 | **`growth.enabled`**（引流总开关）+ **`growth.publish`**（自动发布总开关）+ 按平台的 `growth.publish.pinterest` / `.instagram` / `.facebook` / `.tiktok`，缺省全关 |
| 凭证 | `apiKey` → `SHOP_SECRET_<环境>_PUBLISH_AYRSHARE_API_KEY`（缺省引用 `secret:<环境>/publish/ayrshare/api-key`，可用 `AYRSHARE_API_KEY_REF` 改）；`profileKey` 可选（Business 档以上） |
| 参数 | `AYRSHARE_BASE_URL`（缺省 `https://api.ayrshare.com/api`，dev / staging 指 ayrshare-mock）、`AYRSHARE_CONNECT_URL`（连接账号页）、`AYRSHARE_TIMEOUT_MS`（20000）、`AYRSHARE_ENVIRONMENT`（缺省 `SANDBOX`） |
| 外部前提 | 在 Ayrshare 后台连接好各社媒账号 |

## 未启用或不可用时
- 主用没连接该账号、鉴权失败、限流或请求没发出时，自动换备用 Zernio；已发出但结果未定（5xx、超时）只在 Ayrshare 重试。
- 开关关闭时发布任务整轮跳过（排期照写，打开后补发）。

## 参考
- 实现细节与待真实账号复演的事项：[`CLAUDE.md`](CLAUDE.md)
