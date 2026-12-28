# 中国站站点信息配置（运营主体、营业执照、备案号、客服；cn-#52、cn-#62）

中国站页脚、政策页与帮助页里的运营主体、营业执照、备案号、客服电话等，都来自部署环境里的**站点信息配置文件**。拿到信息后只要填文件、重跑 site-init，不用改代码。

## 配置文件

| 环境 | 文件 |
| --- | --- |
| 中国站 staging（m6） | `deploy/env/cn-staging.site.env` |
| 中国站生产（阿里云，未建） | `deploy/env/cn-prod.site.env`（模板，生产环境建好后由部署环境文件的 `SHOP_SITE_ENV_FILE` 指向它） |

“站点信息”一节的键：

| 键 | 内容 | 显示在哪 | 留空时 |
| --- | --- | --- | --- |
| `SITE_LEGAL_ENTITY_NAME` | 运营主体全称（与营业执照一致） | 政策页“{{legal.entityName}}”、隐私政策“个人信息处理者” | 用站点字标代替 |
| `SITE_LEGAL_CONTACT_EMAIL` | 隐私、法务、客服邮箱 | 政策页“联系我们”、页脚（cn-#103） | 改为“联系客服”链接 |
| `SITE_LEGAL_ADDRESS` | 通信地址（一行） | 政策页 | 不显示 |
| `SITE_BUSINESS_LICENSE_CREDIT_CODE` | 统一社会信用代码（18 位） | 营业执照页（`/business-license`）；填了页脚才有“营业执照”链接（《电子商务法》第 15 条，cn-#114） | 页脚链接与页面都不显示 |
| `SITE_BUSINESS_LICENSE_URL` | 执照照面信息公示链接（https，执照照片或电子营业执照页面） | 营业执照页“查看营业执照”链接 | 不出这个链接 |
| `SITE_BUSINESS_LICENSE_COMPANY_TYPE`、`SITE_BUSINESS_LICENSE_REGISTERED_CAPITAL` | 企业类型、注册资本（照执照原文） | 营业执照页（《网络交易监督管理办法》第十二条，正式上线前必填） | 不显示该项 |
| `SHOP_SECRET_SITE_LEGAL_REPRESENTATIVE`（部署机的 secrets 文件，不进仓库） | 法定代表人姓名 | 营业执照页（同上，必填） | 不显示该项 |
| `SITE_ICP_NO` | ICP 备案号 | 页脚，链接工信部备案系统 | 不显示 |
| `SITE_PSB_NO` | 公安联网备案号 | 页脚，链接公安备案查询页（cn-#137） | 不显示 |
| `SHOP_SECRET_SITE_SERVICE_PHONE`（部署机的 secrets 文件，不进仓库） | 客服电话 | 联系页（页脚不显示，cn-#103） | 不显示 |
| `SITE_SERVICE_HOURS` | 客服服务时间 | 联系页（页脚不显示，cn-#103） | 显示“随时可以留言” |

- 值不加引号，可以有中文和空格；不放密钥。
- 仓库是公开的，客服电话不写进配置文件：在部署机的 secrets 文件（`~/.config/yuanyuan/<环境>.secrets`）加一行 `SHOP_SECRET_SITE_SERVICE_PHONE=<号码>`，再重新部署。环境里设了 `SITE_SERVICE_PHONE`（包括设成空）时以它为准。
- 法定代表人姓名同样只放 secrets 文件：加一行 `SHOP_SECRET_SITE_LEGAL_REPRESENTATIVE=<姓名>`。名称与住所用 `SITE_LEGAL_ENTITY_NAME`、`SITE_LEGAL_ADDRESS`，须与执照一致；登载信息变更后 10 个工作日内更新。
- 格式不对的值不显示：信用代码须是 18 位（数字与大写字母，不含 I、O、S、V、Z），执照链接须以 `https://` 开头。
- 执照照片可以传到对象存储的公开桶（静态域名），把链接填到 `SITE_BUSINESS_LICENSE_URL`。

## 填好后怎么生效

1. 改配置文件并提交（staging 部署从仓库取文件）。
2. 重跑 site-init：
   - staging：重新部署（`DEPLOY_ENV=cn-staging scripts/deploy-dev-local.sh`，迁移后自动跑 site-init），或只在 m6 的部署目录里执行 `scripts/cn/init-site.sh shop-cn-staging`（要带部署时的 compose 参数与 env，见 `docs/runbook/cn-staging-m6.md`）。
   - 生产：部署流程同样在迁移后跑 site-init。
3. 页面最迟 60 秒后更新（站点设置接口缓存 60 秒）。打开买家站首页看页脚，打开 `/policies/privacy` 看主体名与联系邮箱。

site-init 每次运行都按配置文件写回这些值（写入 `sys_config` 的 `site.legal.*`、`site.business-license.*`、`site.icp-no` 等键）：在后台“运行参数”里改的值，下次部署会被配置文件覆盖。要改请改配置文件。
