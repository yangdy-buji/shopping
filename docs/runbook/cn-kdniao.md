# 中国站快递鸟（C3-3a，cn-#33）

接入包 `logistics-kdniao` 随镜像发布，只有 profile `cn` 启用（`shop.channel.logistics.providers: kdniao`，`vsshop.2c` 的物流绑定 `kdniao`，连接 `kdniao-sf`）。履约打单接通随 C3-3b。一条连接 = 一家快递公司的电子面单账号；备用快递公司（中通、圆通）各加一条连接（同一 ApiKey，`shipper-code` 与客户号不同）。

## 需要的资料（用户待办）
- 快递鸟账号：用户 ID（EBusinessID）与 ApiKey，开通电子面单与轨迹推送（会员套餐）。
- 快递公司电子面单账号：顺丰月结卡号（MonthCode）；中通 / 圆通的电子面单客户号与密码（CustomerName / CustomerPwd），找当地网点开通并充值单号。
- 推送地址在快递鸟后台「推送设置」填写（沙箱调通后保存会同步到正式环境）。

## 部署配置
| 项 | 环境变量 / secrets |
|---|---|
| 用户 ID | `KDNIAO_EBUSINESS_ID` |
| 快递公司（缺省 SF） | `KDNIAO_SHIPPER_CODE` |
| 顺丰月结卡号 | `KDNIAO_MONTH_CODE` |
| 付款方式（缺省 3 月结） | `KDNIAO_PAY_TYPE` |
| 网关（缺省正式接口；沙箱 `http://sandboxapi.kdniao.com:8080/kdniaosandbox/gateway/exterfaceInvoke.json`） | `KDNIAO_BASE_URL` |
| ApiKey | secrets `SHOP_SECRET_<环境>_KDNIAO_API_KEY` |
| 电子面单客户号 / 密码（顺丰不需要） | secrets `SHOP_SECRET_<环境>_KDNIAO_CUSTOMER_NAME` / `_CUSTOMER_PWD` |

未配齐时 health 为 DOWN，打单报渠道不可用（履约进重试与待办），美国站不受影响。

## 推送
- 地址 `https://hooks.vsshop.cn/webhooks/logistics/kdniao/kdniao-sf`（表单，RequestData + DataSign，按 ApiKey 验签、核对用户 ID）。
- 一次最多 10 单、每单全量轨迹；每单一行收件箱（去重键 快递公司:运单号:摘要）。回 JSON `{"EBusinessID","UpdateTime","Success":true,"Reason":""}`，5 秒内；验签失败回 400，快递鸟 15 / 30 分钟后重推两次即停（之后轨迹再变化才会推）。
- 「三天无轨迹」「七天无变化」的推送只落收件箱；履约的兜底轮询用即时查询（每日 500 次）。

## 面单
- 顺丰：下单后经 1157 取 PDF 文件，合并打印照旧。
- 中通 / 圆通：快递鸟只给 HTML 打印模板，平台不留存；打印组件（快递鸟云打印或 C-Lodop）上线前不要启用这两条连接打单。
- 取消面单只在未揽件时有效，部分快递公司不支持（返回被拒，到快递公司后台处理）。

## 真实打单验证
只在中国站 staging、用快递鸟沙箱或真实账号的测试单，验完立即取消面单；真实下单前先在对话里确认。
