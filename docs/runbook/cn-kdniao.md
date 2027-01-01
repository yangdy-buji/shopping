# 中国站快递鸟（C3-3a，cn-#33）

接入包 `logistics-kdniao` 随镜像发布，只有 profile `cn` 启用（`shop.channel.logistics.providers: kdniao`，`vsshop.2c` 的物流绑定 `kdniao`，连接 `kdniao-sf`）。履约打单接通随 C3-3b。一条连接 = 一家快递公司的电子面单账号；备用快递公司（中通、圆通）各加一条连接（同一 ApiKey，`shipper-code` 与客户号不同）。

## 需要的资料（用户待办）
- 快递鸟账号：用户 ID（EBusinessID）与 ApiKey，开通电子面单与轨迹推送（会员套餐）。
- 快递公司电子面单账号：顺丰月结卡号（MonthCode）；中通 / 圆通的电子面单客户号与密码（CustomerName / CustomerPwd），找当地网点开通并充值单号。
- 推送地址在快递鸟用户后台「产品管理 → 回调地址」（https://biz.kdniao.com/data-line/callback-setting-view ）填写；保存前会发一次测试请求，后端验签通过才能保存，每次修改都要账号本人的短信验证码。旧文档里的 PushQueryParam 页已不用。地址按快递鸟账号保存：换成公司账号，或改用 `hooks.vsshop.cn` 时，都要重新设置。

## 部署配置
| 项 | 环境变量 / secrets |
|---|---|
| 用户 ID | `KDNIAO_EBUSINESS_ID` |
| 快递公司（缺省 SF） | `KDNIAO_SHIPPER_CODE` |
| 顺丰月结卡号（不写进仓库里的站点文件） | secrets `SHOP_SECRET_KDNIAO_MONTH_CODE` |
| 快递产品（缺省 2 顺丰标快；特快 1） | `KDNIAO_EXP_TYPE` |
| 退货快递产品（空则同上；电商标快等不支持上门取件，要另配） | `KDNIAO_RETURN_EXP_TYPE` |
| 环境标记（正式环境填 `LIVE`） | `KDNIAO_ENVIRONMENT` |
| 付款方式（缺省 3 月结） | `KDNIAO_PAY_TYPE` |
| 轨迹接口（缺省 `paid` 增值版 8008 / 8001；沙箱与开通首月可设 `free`，即 1008 / 1002） | `KDNIAO_TRACKING_TIER` |
| 网关（缺省正式接口；沙箱 `http://sandboxapi.kdniao.com:8080/kdniaosandbox/gateway/exterfaceInvoke.json`） | `KDNIAO_BASE_URL` |
| ApiKey | secrets `SHOP_SECRET_<环境>_KDNIAO_API_KEY` |
| 电子面单客户号 / 密码（顺丰不需要） | secrets `SHOP_SECRET_<环境>_KDNIAO_CUSTOMER_NAME` / `_CUSTOMER_PWD` |

未配齐时 health 为 DOWN，打单报渠道不可用（履约进重试与待办），美国站不受影响。

上线前在部署机跑 `scripts/deploy-prod.sh --check --profile cn` 核对快递鸟配置：用户 ID、ApiKey、月结卡号齐全，`KDNIAO_ENVIRONMENT=LIVE`，`KDNIAO_BASE_URL` 不写，轨迹接口不是 `free`。只核对格式，不访问快递鸟。

## 换账号
现在的账号（Roo voyageseek 空间 `vk_de659135-0dc7-4608-8fd7-6c77534af054`）已是企业资质（用户 2027-01-01 确认），上线不用换，付费套餐就买在这个账号上。以后万一要换，只改部署配置，不改代码：
1. 站点配置 `KDNIAO_EBUSINESS_ID` 换成新用户 ID，secrets `SHOP_SECRET_<环境>_KDNIAO_API_KEY` 换成新 ApiKey，重新部署后端（web 与 worker）。
2. 新账号要重新做：请快递鸟技术开通顺丰 PDF 面单、绑定月结账号、后台填推送地址。
3. 在没有在途包裹时换。推送按新 ApiKey 验签、核对新用户 ID，旧账号的推送会被拒；旧单的面单也不能再用新账号取消。

## 发货地址（C3-3b，cn-#34）
快递鸟要求寄件人省、市、区与手机号齐全，缺了下单被拒（201 地址不全，履约记 ADDRESS_INVALID）。中国站上线前在 `ship_from_address` 登记每个发货仓的中国地址（后台页随 C4-2，之前用迁移或 SQL）：
`state` 省份全名、`city` 地级市、`district` 区县、`region_code` 6 位区划代码、`country = 'CN'`、`zip` 6 位邮编、`phone` 手机号。退货件寄回同一地址。

## 按省运费与选仓（C3-3c，cn-#35）
- 承运商字典：迁移已种中国九家快递（`carrier.country = 'CN'`），商家发货与买家自寄退货只列本站的；停用某家改 `enabled = 0`，`sort_order` 定买家下拉顺序（顺丰第一为缺省选中）；运单号格式 `tracking_regex` 先为空（只校验长度），按快递公司文档核实后补。
- 运费模板：区域类型 `PROVINCE`，regionCodes 填省级区划代码前两位（如 `["65","63"]` 新疆、青海加价，`["54"]` 西藏不配送），其余省份落到 ALL 规则。首重 / 续重单位仍是 oz（1 kg ≈ 35.274 oz），后台按公斤录入随 C4-2。后台模板页还只有全国 / 州两种区域（PROVINCE 随 C4-2），之前用后台接口 `POST /api/admin/v1/fulfillment/freight-templates`（新建）或 `PUT …/{templateId}`（修改）保存。
- 仓到省份时效：表 `warehouse_province_transit`（仓 id、省级代码前两位、天数），按快递公司时效表配置；没配时效的仓排在配了的仓之后，都没配时不按省份选。后台页随 C4-2，之前直接写库：
  `INSERT INTO warehouse_province_transit (warehouse_id, province_code, transit_days, updated_by, updated_at) VALUES (1, '33', 1, 0, UTC_TIMESTAMP(3));`
- 规则链：site-init 已把“就近（省份时效）”插在“整单优先”之后，后台“选仓规则”页可调顺序与时效容差。

## 退货件
发货件缺省不通知快递员：打单后要自己约顺丰（App 或 95338）、送网点，或和网点约好每天固定来收。单量少时可在后台「物流与发货设置」勾选“打单时通知快递员上门取件”（cn-#119），每打一单约一次。

退货件经快递鸟下单时通知快递员上门取件（`IsNotice = 0`，取件时段：北京时间 16 点前约当天，之后约次日 9–18 点），买家不打印面单，只看运单号；售后页不给面单下载链接。

## 推送
- 地址 `https://hooks.vsshop.cn/webhooks/logistics/kdniao/kdniao-sf`（表单，RequestData + DataSign，按 ApiKey 验签、核对用户 ID）。
- 一次最多 10 单、每单全量轨迹；每单一行收件箱（去重键 快递公司:运单号:摘要）。回 JSON `{"EBusinessID","UpdateTime","Success":true,"Reason":""}`，5 秒内；验签失败回 400，快递鸟 15 / 30 分钟后重推两次即停（之后轨迹再变化才会推）。
- 「三天无轨迹」「七天无变化」的推送只落收件箱；履约的兜底轮询用即时查询（对超过 24 小时无更新的包裹每 6 小时一次）。

## 轨迹接口（C3-3e，cn-#49）
- 订阅非本平台下单的运单（买家自寄退货、商家自发货）用 8008、即时查询用 8001（增值版，需付费会员套餐含「在途监控-国内版」）：同一单号 40 天内不限次、算 1 单，并发 10 次 / 秒；推送 RequestType 102，解析与 101 相同。
- 免费测试接口 1008 / 1002 只在沙箱与付费会员开通首月可用（30 天后快递鸟关闭），用 `KDNIAO_TRACKING_TIER=free` 切换；增值版没有沙箱，只能用真实单号验证。
- 顺丰查轨迹要寄件人或收件人手机号后四位：平台在中国站从订单收货人手机号取后四位（买家自寄退货时买家即寄件人），没有时用发货地址的手机号，经物流契约 1.2 的 `TrackingHint` 传入，报文字段 `CustomerName`；中通同样要传，其他快递公司不传。只传后四位、日志不记。

## 面单
- 顺丰：下单传 `LogisticsRouteCode=OPEN`，再经 1157 取 PDF 文件。1157 只在下单后 24 小时内有效，所以打单成功后立即取回、加密存 `package_label_file`（30 天后清理），打印读已存的；没取到的由任务 `fulfillment.label-file-fetch` 每 10 分钟补取，超过 24 小时仍没有就作废重打。PDF 模式要快递鸟技术给账号开通，没开通时取不到面单文件。
- 打单失败时后台“发货中心”在失败原因下显示快递鸟的说明（已去掉姓名、电话、地址），如“105 没有可用套餐”。
- 面单备注（Remark）最长 20 字，超出截断（C3-3e）。
- 中通 / 圆通：快递鸟只给 HTML 打印模板，平台不留存；打印组件（快递鸟云打印或 C-Lodop）上线前不要启用这两条连接打单。
- 取消面单只在未揽件时有效，部分快递公司不支持（返回被拒，到快递公司后台处理）。

## 即时配送（cn-#170）
和电子面单是两个产品，要在快递鸟单独开通并充值；用户 ID 与 ApiKey 和电子面单通用（2027-01-01 实测，未开通时询价返回 `2003 该平台不支持即时配`）。在现有账号上开，由用户办。
1. 站点文件填 `KDNIAO_INSTANT_CUSTOMER_CODE`、`KDNIAO_INSTANT_ENVIRONMENT=LIVE`；ApiKey 用 `KDNIAO_INSTANT_API_KEY_REF` 指到电子面单那一条（也可另写 `SHOP_SECRET_<环境>_KDNIAO_INSTANT_API_KEY`）；`KDNIAO_INSTANT_BASE_URL` 不填。
2. 状态推送地址随单下发（`KDNIAO_INSTANT_NOTIFY_URL`，缺省 `https://hooks.vsshop.cn/webhooks/instant/kdniao-instant/kdniao-instant-main`），不用在快递鸟后台登记。
3. 没配齐时即时配送不可选，其他不受影响。www.vsshop.cn 目前故意不配（也不接模拟服务，免得买家选到假的配送）；中国站彩排环境接模拟服务。
4. 真实叫骑手会扣余额，每次都要用户当次同意。

## 模拟服务（C5-1b）

账号就绪前中国站 staging 用快递鸟模拟服务 `deploy/docker/kdniao-mock`（接口、控制接口与切换方法见其 README；`KDNIAO_BASE_URL=http://kdniao-mock:12122`，ApiKey 为部署脚本生成的模拟值）。

## 测试站切到真实快递鸟

试用 2026-12-25 已领（电子面单 100 次、在途监控 500 单，各 7 天）。只需要这两项：1007 / 1157 / 1147 属于电子面单，8001 / 8008 与推送属于在途监控；「快递查询」（8002）等其他服务没有调用。

部署之前：
1. 后台「物流与发货设置」关闭「自动打单」。不关的话，测试站每个付款订单过了冷静期都会向顺丰真实下单。
2. 确认没有未签收的模拟包裹：切换后模拟运单查不到轨迹，也不能取消。
3. 后台登记真实发货地址（省、市、区、联系人、手机号），并建好按公斤的顺丰运费模板。
4. m6 的 secrets 文件加 `SHOP_SECRET_STAGING_KDNIAO_LIVE_API_KEY`（真实 ApiKey）与 `SHOP_SECRET_KDNIAO_MONTH_CODE`（月结卡号），值从 Roo 凭证取，不进仓库、不打印。不用 `SHOP_SECRET_STAGING_KDNIAO_API_KEY`：那是部署脚本给 kdniao-mock 生成的模拟值。

2026-12-25 已用真实账号直接调接口核对（用户同意）：
- 1007（标快、`OPEN`、月结）→ 1157 → 1147 全部成功：月结卡号不用先在快递鸟绑定，顺丰 PDF 面单不用请客服开通；面单文件在 `http://resources.kdniao.com`（http，部署机要能访问）。
- 两张已签收的真实顺丰单经 8002 查到完整轨迹，时间格式 `yyyy-MM-dd HH:mm:ss`、状态码 1 / 2 / 202 / 204 / 311 与 `KdniaoCodec` 的解析一致。
- 领了在途监控试用后，8001 即时查询与 8008 订阅也成功；没领时两者都回「业务错误[没有可用套餐]」且不带 ResultCode。推送还没验过，要等推送地址配好。

切换（`deploy/env/cn-staging.site.env`，cn-#117）：
```
KDNIAO_ENVIRONMENT=LIVE
KDNIAO_BASE_URL=
KDNIAO_EBUSINESS_ID=1943950
KDNIAO_API_KEY_REF=secret:staging/kdniao-live/api-key
```
快递鸟后台「产品管理 → 回调地址」填 `https://www.vsshop.cn/webhooks/logistics/kdniao/kdniao-sf`（测试站的 `hooks.vsshop.cn` 还没有解析）。2026-12-25 已部署并设好，快递鸟的测试请求验签通过；真实包裹的轨迹推送还没验过。

验证顺序：真实在途单号查轨迹（不下单）→ 手动打一张面单、核对 PDF、立即取消 → 真寄一个包裹，看揽收、在途、签收推送 → 上门退货一单。后三步每次先问用户。换回模拟服务：`KDNIAO_BASE_URL=http://kdniao-mock:12122`、`KDNIAO_EBUSINESS_ID=1999999`，去掉另外两项再部署；没换回之前保持自动打单关闭。

## 真实打单验证
只在中国站 staging、用快递鸟沙箱或真实账号的测试单，验完立即取消面单；真实下单前先在对话里确认。
