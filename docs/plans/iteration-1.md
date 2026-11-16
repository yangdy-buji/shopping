# 迭代 1 实施计划：商品与浏览内核（2026-11-09 – 11-20）

规格来源：一期实施计划“迭代 1”；领域页“商品（产品库与商家商品）”“价格模型”“Agent 发品与发品协议”“库存与仓储”“搜索与导购”“用户、商家与权限”；专题“系统交互”§5 事件目录；角色与交互“买家端”“管理后台（一期）”。

**退出标准**：Claude 读取公网技能包，按规范提交 20 个真实商品，校验打回后修正通过，商品出现在买家端搜索与详情页；运营用表单改价后详情页即时生效。

## 交付方式

每个切片一个 PR，CI 通过即合并并自动部署 dev。每个切片自带：迁移脚本与表归属登记、领域测试、模块集成测试（Testcontainers）、接口契约（OpenAPI 生成到 frontend/api-client）、模块 CLAUDE.md 更新、对应前端页面。

## 切片

| # | 切片 | 后端 | 前端 | 依赖 |
| --- | --- | --- | --- | --- |
| 1 | 账号与权限（已完成） | 买家：邮箱验证码一步登录注册、Google 登录（Apple 待开发者账号）、会话 Cookie + CSRF、地址簿与 verifyAddress（EasyPost 适配，先用桩）；员工：邮箱 + 密码 + 强制 TOTP、角色与权限点；验证码邮件经 notification.sendNow → channel-messaging（本地发到 Mailpit） | 买家端：登录注册、地址簿；管理后台：登录、按权限菜单 | — |
| 2 | 商品、价格与库存（已完成，PR #14） | 类目、属性（含 code）、类目模板、品牌、前台类目；款与产品、产品提交与审核；offer 与上下架前置条件；店铺保修条款；已授权品牌清单与快速通道；价格（offer_price、取价规则、限时价、MSRP 核验、前期价、护栏与改价单、改价日志、每日快照）；库存（单仓、stock / stock_log、预占 / 扣减 / 释放 / 回补、调整、OfferChanged 建 0 库存行）；事件 ProductChanged / OfferChanged / ProductSubmissionReviewed / PriceChanged / StockChanged | 管理后台：类目与属性、商品管理（表单）、价格编辑、库存调整 | 1 |
| 3 | 发品协议 v1（已完成，PR #21） | listing-md/v1 解析与校验器（按问题代码）、按类目生成规范、提交记录与打回、转换为 offer 草稿 / product_submission（先匹配后建品）、商家 API Key 鉴权（open-auth）、web-open 接口、技能包公网发布 | 管理后台：发品提交记录（问题定位到字段，表单复用同一校验器） | 1、2 |
| 4 | 搜索与 CMS（已完成，PR #18） | OpenSearch 索引（按 family 折叠）、事件驱动同步与全量重建、关键词 / 类目 / 属性筛选 / 排序；CMS 首页楼层 | 买家端：首页、类目、搜索结果；管理后台：首页配置 | 2 |
| 5 | 商品详情与收尾（已完成，PR #19） | 买家详情接口（产品 + offers + 有效价 + 可售）、SEO（slug、canonical、JSON-LD、状态码） | 买家端：商品详情（变体切换、划线价展示规则）；E2E 主路径 | 1–4 |
| 6 | 退出演示（已完成，记录见 docs/demos/iteration-1/） | 用 Claude 读公网技能包走 20 个商品的发品、打回、修正；表单改价即时生效 | — | 全部 |

账号先做：管理后台的商品、价格、库存接口从一开始就需要员工身份与权限点；上架前置条件需要库存可售判定，所以商品、价格与库存合为一个切片。

## 本迭代不做（按设计分期）

召回单（迭代 5）、offer 可搭配服务（迭代 6 送装）、定时上下架、标签与扩展定义框架（entity_tag / ext_definition，表字段先保留，cap_flags 默认 0）、MCP（迭代 5）、站内发品助手 listing-agent、评价（迭代 5）、价格表与阶梯价（二期）。

## 外部依赖与本地替代

| 依赖 | 本迭代做法 | 切换条件 |
| --- | --- | --- |
| S3（商品图片） | 本地 MinIO（S3 API 兼容） | AWS 就绪后换 S3 + CloudFront |
| SES（验证码邮件） | 本地 Mailpit 收信；SES 适配器按沙箱实现 | SES 生产额度与发件域 |
| Google 登录 | 完整实现，测试用模拟身份提供方 | 用户提供 OAuth 客户端后写入环境变量 |
| Apple 登录 | 接口与模型预留 | Apple 开发者账号（D-U-N-S） |
| EasyPost 地址校验 | 适配器 + 录制响应的单测，运行时用本地桩 | 用户提供测试 key（EASYPOST_API_KEY） |
| 技能包公网地址 open.vsmall.cc | dev 上由 web-open 提供同一路径 | 平台正式域名 |

以上 MinIO、Mailpit 替代 LocalStack 为用户确认的设计变更（2026-11-01），已记入 docs/design-changes/iteration-1.md。
