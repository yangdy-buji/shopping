# 中国站顺丰直连（cn-#126）

接入包 `logistics-sf` 直接对接顺丰开放平台。中国站同一时间只有一个当前物流提供方：打单、取消、轨迹、推送、预计送达、实际运费都走它，不混用。当前提供方是 `shop.channel.logistics.providers` 的第一个，缺省 `kdniao`（快递鸟）。

现在的进度：顺丰能查预计送达和实际运费，还不能下单、出面单、查轨迹，所以**现在不要把 `sf` 放到第一位**：放了会全部打单失败。后台切换与下单能力随后续 PR。

## 配置
| 项 | 环境变量 / secrets |
|---|---|
| 顾客编码 | secrets `SHOP_SECRET_<环境>_SF_PARTNER_ID` |
| 校验码（沙箱与生产不同） | secrets `SHOP_SECRET_<环境>_SF_CHECK_WORD` |
| 月结卡号 | secrets `SHOP_SECRET_<环境>_SF_MONTHLY_CARD` |
| 环境（缺省 `SANDBOX`，生产填 `LIVE`） | `SF_ENVIRONMENT` |
| 签名方式（`simple` 简易 MD5 / `standard` 标准 MD5，与控制台里应用的设置一致） | `SF_SIGN_TYPE` |
| 查时效的产品（缺省 2 顺丰标快，1 顺丰特快） | `SF_BUSINESS_TYPE` |
| 网关（缺省按环境选；填了就只发到这里） | `SF_BASE_URL` |

- 生产地址缺省 `https://sfapi.sf-express.com/std/service`（控制台显示的地址）。公开文档写的是 bspgw，需要时用 `SF_BASE_URL` 改。
- 仓库是公开的，顾客编码、校验码、月结卡号只放部署机 secrets 文件。
- 沙箱用官方公开的测试月结卡号；沙箱的预计送达固定返回 2020-10-01，会被当作无效并回退，所以沙箱看不到顺丰日期。

## 预计送达
只在中国站、当前提供方是顺丰、由平台自营仓发货、收货地选到市时向顺丰查；其余一律按“仓到省份天数”估算，页面也不显示“顺丰速运”。供应商代发、三方仓、商家配送不查。

- 揽收时间 = 平台算出的发货日（截单、备货天数、节假日）当天的固定钟点。
- 结果按发货市、收货市、发货日、重量档缓存；失败或没有结果也缓存一小会儿。
- 超时、报错、熔断、Redis 不可用、日期不合理都回退，不影响试算和下单。

后台“系统参数”可调：
| 键 | 缺省 | 含义 |
|---|---|---|
| `fulfillment.carrier-delivery-time.pickup-time` | 18:00 | 揽收钟点（发货仓当地时间） |
| `fulfillment.carrier-delivery-time.cache-ttl` | PT12H | 结果缓存时间 |
| `fulfillment.carrier-delivery-time.failure-ttl` | PT2M | 失败后多久内不再查同一线路 |
| `fulfillment.carrier-delivery-time.max-days` | 30 | 晚于发货日超过这么多天当作无效 |

日志搜 `carrier delivery time`：`unavailable, falling back` 是查询失败后回退，`ignored` 是日期不合理。

## 用上顺丰日期后的影响
顺丰给的日期通常比“仓到省份天数”更早、范围更窄，写进订单的承诺送达日期也跟着变早。以下几处以它为准，会相应提前：没有签收信息时的自动完成、买家可以申请“未收到货”的时间、丢件判定。切换前确认能接受，需要时调大对应的缓冲天数。

## 回退
把当前提供方改回 `kdniao`，预计送达立即恢复按“仓到省份天数”。已写进订单的承诺日期不变。
