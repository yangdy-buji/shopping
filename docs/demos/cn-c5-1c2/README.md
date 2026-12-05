# 中国站 C5-1c2 演示记录：支付宝模拟服务整链（m6 中国站 staging）

- 时间：2026-12-05；部署：cn-staging `dd227293`（C5-1c2 + 其上的 C5-1d 诺诺模拟服务；m6 一度 SSH 不通，两片合并一次部署验证，支付宝部分与本 PR 内容相同）
- 命令：`ssh m6 'cd ~/shop-deploy/cn-staging && python3 -u -' < scripts/demo/cn-site/payment-chain.py`
- 结果：整链 **40 / 40 通过**（含 C5-1c1 的微信、快递鸟 25 项与 C5-1d 的发票 5 项）；本切片新增的支付宝 C 单 8 项与 alipay-mock 健康 1 项全部通过

## 覆盖（支付宝部分）
| 环节 | 结果 |
| --- | --- |
| alipay-mock 健康 | 通过 |
| C 单结算（59.00 + 运费 5.95 = 64.95 CNY），收银台下发 `REDIRECT_URL`，产品码 `FAST_INSTANT_TRADE_PAY`（电脑网站支付） | 通过 |
| 打开平台本地签名的支付页地址 → 模拟服务验签（RSA2）、建交易，返回 200 | 通过 |
| 模拟付款 → 异步通知（RSA2 签名表单）经网关送达、平台验签并应答 `success` → 支付结果页 SUCCEEDED | 通过 |
| 付款后买家取消 → 支付宝同步退款（`fund_change=Y`）→ 平台退款单 SUCCEEDED → 支付宝交易 `TRADE_CLOSED` → 订单 CLOSED | 通过 |

## 未验证
- 支付宝交易账单对账：平台次日拉前一天账单，本次没有等；模拟服务的账单下载地址、GBK zip（明细与汇总 CSV）由单测覆盖（`deploy/docker/alipay-mock/test.mjs`），平台解析由 `payment-alipay` 包的单测覆盖。
- 手机网站支付（`QUICK_WAP_WAY`）：平台按客户端选择，演示只走电脑网站；模拟服务两种产品码由单测覆盖。
- 演示前的数据准备同 `docs/demos/cn-c5-1c1/`（geo_region 样例三行、演示税率）。

## 输出摘录
```
==> C 单：支付宝电脑网站支付
  [C] 结算：商品 59.00，运费 5.95，应付 64.95 CNY
  [OK] [C] 收银台下发支付宝支付页跳转地址: 期望 REDIRECT_URL，实际 REDIRECT_URL
  [OK] [C] 电脑网站支付: 期望 FAST_INSTANT_TRADE_PAY，实际 FAST_INSTANT_TRADE_PAY
  [OK] [C] 打开支付宝支付页（模拟服务验签、建交易）: 期望 200，实际 200
  [OK] [C] 异步通知（RSA2 签名表单）送达网关并应答 success: 期望 True，实际 True
  [OK] [C] 支付结果页: 期望 SUCCEEDED，实际 SUCCEEDED

==> C 单：付款后买家取消 → 支付宝退款（同步应答 fund_change=Y）
  [OK] [C] 平台退款单: 期望 SUCCEEDED，实际 SUCCEEDED
  [OK] [C] 支付宝交易全额退款后关闭: 期望 TRADE_CLOSED，实际 TRADE_CLOSED
  [OK] [C] 订单状态（全额退款后关闭）: 期望 CLOSED，实际 CLOSED
```
