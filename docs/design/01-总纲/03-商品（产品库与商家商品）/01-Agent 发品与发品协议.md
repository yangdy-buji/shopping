

## 迭代 1 实现细化（2026-11，以代码与迁移脚本为准）

明细见代码库 docs/design-changes/iteration-1.md #43–#69。

- **开放接口鉴权（open-auth）**：OpenApiKeyApi 放 user.api（Modulith 命名接口不覆盖子包）；authenticate 无效时不区分原因；库里只存前缀与 HMAC；轮换 = 签发新 Key、旧 Key 重叠 24 小时后过期（open_api_key 增 rotated_from、version）；新权限点 open:manage（敏感，仅管理员）。
- **限流（数值待用户确认）**：每 Key 每分钟 120、validate 每商家每分钟 60、submit 每商家每日 500 / 每 externalRef 每日 20，sys_config 可调。
- **提交规则（待用户确认）**：无可识别 externalRef / revision 不落记录（422）；同一 revision 不同内容 409；新版本通过同步校验时才把旧的审核中版本置 SUPERSEDED。
- **原文存储（待用户确认）**：listing_submission 增 content（原文暂存库中，迁到对象存储留后续）、reviewer_id；listing_submission_offer 冗余 seller_id、external_ref。
- **问题代码**：新增 SPECIFICATION_CONFLICT（WARNING）；设计未给代码的规则映射到已有代码（标题超长 / 卖点条数 → FIELD_TYPE，全大写 → CONTENT_PROHIBITED_WORD 警告，正文外链 → CONTENT_HTML，文档内 GTIN / sellerSku 重复 → GTIN_IN_USE / SKU_CONFLICT）。
- **格式细化**：hazmat 可写 NONE 或 {hazmatClass, unNumber}；数值可带单位；gtin 须为加引号字符串；内置锂电池 + hazmat NONE 合法。
- **先匹配口径（待用户确认）**：GTIN 精确；否则品牌 + 型号 + 变体维度全部一致且唯一的 ACTIVE 产品；GTIN 命中停产 / 封禁产品整单 409；部分命中时未命中变体进新款。
- **多变体绑定（待用户确认，同商品页“多变体提交”）**：SubmitProductCommand 增 listingSubmissionNo、variantSellerSkus，审核通过按 sellerSku 绑定对应变体并回填 listing_submission_offer.product_id；表单单变体路径不变。
- **修改建议范围（待用户确认）**：比较标题、卖点、包装清单、图文、型号、毛重；不比较图片；属性与包装尺寸暂不能提议。
- **合规与净含量来源（待用户确认）**：合规必填取类目 compliance_flags；“要求净含量”用 compliance_flags 中的 NET_CONTENT 标记。
- **图片（是否改经 channel 待用户确认）**：URL 抓取与转存在商品模块 infrastructure（SSRF 防护：解析一次并固定连接到已校验地址，逐跳重定向复验；支持 JPEG / PNG / GIF / WebP），转存到对象存储（key 为内容 sha256），转存前复验尺寸与白底；uploadId 预签名上传暂未开放。
- **图文**：Description 用 CommonMark 渲染（原始 HTML 转义）后经白名单净化写 detailHtml。
- **技能包**：dev 由 web-open 提供 /skills/listing/…、/.well-known/agent-skills.json、/llms.txt；zip 内容不变则 sha256 不变；listing_skill_release 表与发布双人复核未做（待用户确认）。
- **其他**：提交单号 LS + 雪花 id 的 36 进制（避免 19 位数字被日志当作卡号掩码）；open 分组 OpenAPI 进 CI 做破坏性变更比对；提交记录“通过”时联动命中产品库 offer 的内容审核。
