# kdniao-mock — 快递鸟本地模拟服务

中国站 C5-1b（变更 cn-#50）。快递鸟账号（用户 ID、ApiKey、顺丰月结）就绪之前，中国站 staging 的物流接入包 `logistics-kdniao`（`plugins/shop-plugin-logistics-kdniao`，连接 `kdniao-sf`）对接它，打单、面单、取消与轨迹才走得通。Node 22 标准库，无依赖，状态在内存（重启清空）。

## 接口
接入包填了 `base-url` 时所有接口都发到这一个地址，模拟服务按表单里的 `RequestType` 分派（路径不限）。请求是表单：`RequestData`（JSON 原文）、`EBusinessID`、`RequestType`、`DataSign`、`DataType=2`；应答一律 HTTP 200，以 `Success` / `ResultCode` 表示结果。

| RequestType | 说明 |
| --- | --- |
| `1007` 电子面单 | 出运单号（顺丰 `SF` + 12 位，其他 `7` + 12 位；从启动时秒数 × 100 起编，容器重启或 reset 后不会与平台库里已有的运单号重复），返回 `Order` 与 `PrintTemplate`；同一 `OrderCode` 再下单回 `106` 与第一次的运单号；收寄件人缺姓名、省市、地址或电话回 `101`。下单成功自动订阅轨迹 |
| `1157` 面单文件 | 只有顺丰：`Order.TemplateData[0].TemplateUrl` 指向 `GET /_mock/labels/<运单号>.pdf`（单页 PDF 占位） |
| `1147` 取消 | 未揽收的成功；已有轨迹（揽收后）回 `209` |
| `8008` / `1008` 订阅 | 顺丰必须带 `CustomerName`（手机号后四位），否则 `101` |
| `8001` / `1002` 查询 | 返回 `State`（`StateEx` 首位）、`StateEx`、`Traces`；还没有轨迹时 `Success:false`、`Reason` 暂无轨迹信息 |

必填项按现行文档校验（cn-#93），不符回 `105` 与说明：顺丰 1007 要 `LogisticsRouteCode=OPEN`；`IsNotice=0` 要 `StartDate` / `EndDate`；1157 只在下单后 24 小时内有效；顺丰、中通的订阅与查询要手机号后四位，其他快递公司不可传。

控制接口（不是快递鸟接口）：

| 接口 | 说明 |
| --- | --- |
| `GET /_mock/health` | 健康检查 |
| `GET /_mock/orders` | 下过的单（订单编号、快递公司、运单号、是否取消、当前状态） |
| `POST /_mock/tracks/<运单号>/advance?state=1` | 给运单加一条轨迹（`state` 为快递鸟状态码：1 揽收、2 在途、202 派件中、211 驿站、3 签收、404 拒收…；可选 `station` 描述、`location` 城市）并推送到 `KDNIAO_MOCK_PUSH_URL`。推送类型 `type` 缺省按订阅方式：经 8008 订阅的 `102`、其余 `101`（模拟服务的取值，可用 `type=101|102` 指定） |
| `GET /_mock/pushes` | 最近的推送结果（状态码、平台应答、是否成功） |
| `POST /_mock/fault` | 故障注入：`{"code": "201", "reason": "地址不全", "count": 1}` 之后 1 次 1007 回该结果码（`count` 缺省为一直）；`{"code": ""}` 清除 |
| `POST /_mock/reset` | 清空订单、轨迹、推送与故障 |

验签：设了 `KDNIAO_MOCK_API_KEY` 时按文档算法 `Base64(小写十六进制 MD5(RequestData + ApiKey))` 核对 `DataSign`（与接入包 `KdniaoCodec.sign` 同一算法），推送也用它签名；设了 `KDNIAO_MOCK_EBUSINESS_ID` 时核对用户 ID。不符回 `104`（模拟服务的取值，接入包按鉴权失败处理）。日志只打印方法、路径、结果码与运单号，不打印收寄件人。

## 即时配送（cn-#170，`instant.mjs`）
供接入包 `instant-kdniao`（连接 `kdniao-instant-main`）对接。表单字段是小驼峰 `requestData`、`customerCode`、`interfaceType`、`dataSign`；用户 ID、ApiKey 与上面相同。

| interfaceType | 说明 |
| --- | --- |
| `2201` 询价 | 按 `intraCode` 逐家给价（起步价加里程），直线超过 20 公里回 `2012` |
| `2202` 下单 | 返回 `kdnOrderCode`；同一 `orderCode` 再下单回 `2004`，不给原单号 |
| `2203` / `2204` 取消试算 / 取消 | 取货前可取消，接单后违约金 2 元；之后回 `2999`；取消成功不推送 |
| `2205` 查单 | 状态、运费、骑手（模拟姓名电话） |

控制接口：`GET /_mock/instant/orders`；`POST /_mock/instant/orders/<快递鸟单号>/advance?status=201`（100、201、202、300、401、402、500、600 改状态，206 只推费用，可带 `fee`；推送到下单时的 `notifyUrl`）；`POST /_mock/instant/fault`：`{"type": "2202", "code": 2002, "reason": "余额不足", "count": 1}`。

## 运行与测试
- compose 服务 `kdniao-mock`（profile `cn-mocks`，只在中国站部署启动；容器内 `http://kdniao-mock:12122`，中国站 staging 主机端口 22122）。后端经 `deploy/env/cn-staging.site.env` 的 `KDNIAO_BASE_URL` / `KDNIAO_EBUSINESS_ID` 指向它；ApiKey 由部署脚本首次部署时随机生成（secrets 文件 `SHOP_SECRET_STAGING_KDNIAO_API_KEY`），同时传给模拟服务与后端。推送地址缺省 `http://gateway:8000/webhooks/logistics/kdniao/kdniao-sf`。
- `node --test deploy/docker/kdniao-mock/test.mjs`（门禁 mocks 一道）。
- 切到真实快递鸟：`KDNIAO_BASE_URL` 留空（或填快递鸟沙箱网关），填真实用户 ID 与顺丰月结卡号，secrets 文件换成真实 ApiKey，快递鸟后台填推送地址（`docs/runbook/cn-kdniao.md`）。
