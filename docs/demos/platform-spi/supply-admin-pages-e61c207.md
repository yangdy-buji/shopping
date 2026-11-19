# 供应链管理后台页面走查（dev `e61c207`）

平台 SPI 计划 S8。脚本 `scripts/demo/platform-spi/supply-admin-pages.py`：三个预置角色的一次性员工各打开供应链 8 个页面（无头 Chromium），截图 24 张在本机 `~/.cache/shop-spi/S8-walk/supply-admin-pages-e61c207/`（png 不入库：纯文档门禁只放行 `docs/design/images/` 下的图片）。2026-11-19 运行。

| 角色 | 页面 | 结果 | 说明 |
| --- | --- | --- | --- |
| 自营运营 | `menu` | 通过 | 供应链菜单可见 |
| 自营运营 | `/supply/purchase-orders` | 通过 | 页面正常 |
| 自营运营 | `/supply/exceptions` | 通过 | 页面正常 |
| 自营运营 | `/supply/catalog` | 通过 | 页面正常；「登记货源」可见 |
| 自营运营 | `/supply/bindings` | 通过 | 页面正常；「新建绑定」可见 |
| 自营运营 | `/supply/suppliers` | 通过 | 页面正常；「新建供应商」可见 |
| 自营运营 | `/supply/carrier-mappings` | 通过 | 页面正常 |
| 自营运营 | `/supply/health` | 通过 | 页面正常 |
| 自营运营 | `/supply/manual-orders` | 通过 | 页面正常；「库存录入」可见 |
| 财务 | `menu` | 通过 | 供应链菜单可见 |
| 财务 | `/supply/purchase-orders` | 通过 | 页面正常 |
| 财务 | `/supply/exceptions` | 通过 | 页面正常 |
| 财务 | `/supply/catalog` | 通过 | 页面正常；「登记货源」隐藏 |
| 财务 | `/supply/bindings` | 通过 | 页面正常；「新建绑定」隐藏 |
| 财务 | `/supply/suppliers` | 通过 | 页面正常；「新建供应商」隐藏 |
| 财务 | `/supply/carrier-mappings` | 通过 | 页面正常 |
| 财务 | `/supply/health` | 通过 | 页面正常 |
| 财务 | `/supply/manual-orders` | 通过 | 403 页 |
| 客服 | `menu` | 通过 | 供应链菜单不可见 |
| 客服 | `/supply/purchase-orders` | 通过 | 403 页 |
| 客服 | `/supply/exceptions` | 通过 | 403 页 |
| 客服 | `/supply/catalog` | 通过 | 403 页 |
| 客服 | `/supply/bindings` | 通过 | 403 页 |
| 客服 | `/supply/suppliers` | 通过 | 403 页 |
| 客服 | `/supply/carrier-mappings` | 通过 | 403 页 |
| 客服 | `/supply/health` | 通过 | 403 页 |
| 客服 | `/supply/manual-orders` | 通过 | 403 页 |

合计 27 / 27 通过。
