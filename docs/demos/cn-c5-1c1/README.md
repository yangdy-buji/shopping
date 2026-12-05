# 中国站 C5-1c1 演示记录：微信支付模拟服务整链（m6 中国站 staging）

- 时间：2026-12-05（UTC 07:10 前后）；部署：cn-staging `5f2f00fb`（C5-1c1 + Alpine 源修复，内容与本 PR 相同，演示脚本另行送到 m6 执行）
- 命令：`ssh m6 'cd ~/shop-deploy/cn-staging && python3 -u -' < scripts/demo/cn-site/payment-chain.py`
- 结果：**25 / 25 通过**

## 覆盖
| 环节 | 结果 |
| --- | --- |
| 模拟服务健康（wechatpay / kdniao / aliyun-sms）、站点币种 CNY | 通过 |
| 后台：杭州仓（区县代码 330106 回填省市区）、发货地址、仓到省时效、商品、¥59.00、入库 10 件、自动上架 | 通过 |
| 买家：手机号验证码注册（短信模拟服务取码）、杭州西湖区地址 | 通过 |
| A、B 两单结算（商品 59.00 + 运费 5.95 = 64.95 CNY），收银台下发 `QR_CODE`（`weixin://wxpay/bizpayurl?pr=<txnNo>`） | 通过 |
| 模拟服务付款 → `TRANSACTION.SUCCESS` 加密回调经网关送达、平台验签解密；支付结果页 SUCCEEDED、支付流水 SUCCEEDED、订单待发货 | 通过 |
| B 单付款后取消 → 微信退款 6495 分（先 PROCESSING）→ `REFUND.SUCCESS` 回调送达 → 平台退款单 SUCCEEDED → 订单 CLOSED | 通过 |
| A 单自动打单（快递鸟 1007，顺丰运单 SF…）→ 扫码出库 → 揽收、签收推送平台应答 Success → 订单 delivered_at 已记录 | 通过 |

## 演示前的数据准备（只在 cn-staging）
- `geo_region` 正式数据待用户同意下载：脚本补了浙江省 / 杭州市 / 西湖区三行样例（与集成测试同一组）。
- 价内税税率表 `tax.cn-inclusive.rates` 为空时商品不能上架：脚本设了演示值 `1090511010000000000=0.13,SHIPPING=0.09`（与集成测试同一组）；正式税率待会计确认（handoff 已有该待办）。
- 管理员首次登录绑定 TOTP，密钥在 m6 的 `~/.config/yuanyuan/cn-staging.admin-totp`（600，不入库）。

## 未验证
- 微信交易账单对账：平台在北京时间次日 `bill-ready-hour` 后拉前一天账单，本次没有等。模拟服务的账单接口、下载与 SHA1 由单测覆盖（`deploy/docker/wechatpay-mock/test.mjs`），平台按次日对账结果另记。
- 小程序 JSAPI 支付与发货信息录入：需要小程序登录（openid），网页扫码单不上传发货信息；模拟服务这两部分由单测覆盖，平台侧由 CnSiteIntegrationTest 覆盖。

## 输出摘录
```
==> A 单：微信扫码付款
  [A] 结算：商品 59.00，运费 5.95，应付 64.95 CNY
  [OK] [A] 收银台下发微信扫码链接: 期望 QR_CODE，实际 QR_CODE
  [OK] [A] 扫码链接: 期望 weixin://wxpay/bizpayurl，实际 weixin://wxpay/bizpayurl
  [OK] [A] 支付成功回调（加密、平台签名）送达网关: 期望 True，实际 True
  [OK] [A] 支付结果页: 期望 SUCCEEDED，实际 SUCCEEDED
  [OK] [A] 支付流水: 期望 SUCCEEDED，实际 SUCCEEDED

==> B 单：微信扫码付款
  [B] 结算：商品 59.00，运费 5.95，应付 64.95 CNY
  [OK] [B] 收银台下发微信扫码链接: 期望 QR_CODE，实际 QR_CODE
  [OK] [B] 扫码链接: 期望 weixin://wxpay/bizpayurl，实际 weixin://wxpay/bizpayurl
  [OK] [B] 支付成功回调（加密、平台签名）送达网关: 期望 True，实际 True
  [OK] [B] 支付结果页: 期望 SUCCEEDED，实际 SUCCEEDED
  [OK] [B] 支付流水: 期望 SUCCEEDED，实际 SUCCEEDED

==> 另一单：付款后买家取消 → 微信退款（先 PROCESSING，约 3 秒后 SUCCESS 回调）
  [OK] 退款金额（分）: 期望 6495，实际 6495
  [OK] REFUND.SUCCESS 回调送达网关: 期望 True，实际 True
  [OK] 平台退款单: 期望 SUCCEEDED，实际 SUCCEEDED
  [OK] 订单状态（全额退款后关闭）: 期望 CLOSED，实际 CLOSED

==> 履约：自动打单（快递鸟 1007）→ 扫码出库 → 揽收、签收推送
  [OK] 快递鸟顺丰运单号: 期望 SF…，实际 SF000000000003
  [OK] 快递鸟模拟服务收到电子面单请求: 期望 1，实际 1
  [OK] 扫码出库：包裹全部出库: 期望 True，实际 True
  [OK] 轨迹推送 state=1 平台应答 Success: 期望 True，实际 True
  [OK] 轨迹推送 state=3 平台应答 Success: 期望 True，实际 True
  [OK] 签收：订单 delivered_at 已记录: 期望 是，实际 是
  小程序发货信息录入：0 条（网页扫码单不上传，属预期）

==> 微信交易账单（北京时间今天，模拟服务生成）
  今天模拟服务里的订单 6、退款 3；平台按 bill-ready-hour 次日拉 2026-12-05 的账单对账（本演示不等）
  发货设置已恢复（冷静期 30 分钟）

结果：25 / 25 通过
```
