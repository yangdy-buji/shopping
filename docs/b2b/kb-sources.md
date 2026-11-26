# B2B 知识库文章来源对照

数据文件 `scripts/b2b/kb_articles.json`，发布脚本 `scripts/b2b/kb_seed.py`。来源是站点仓库（`~/works/voyageseek`，分支 b2b）的 `src/content/pages/*.{en,zh}.html`，
以及站点已显示的 9 篇导入文章（`site-*`、`faq-N`，内容来自站点目录的贸易说明，站点商品页上可见）。页面简称：
about = 公司信息页，contact = 企业联系页，inquiry = 买家询盘页，collections = 合作方式页，policy = 交易政策页（`trade-policy`，与 `shipping-returns` 内容相同），
terms = 服务条款页，privacy = 隐私政策页。

写作规则：只写站点已写明的事实与流程；站点没有的价格、交期天数、起订量数字、费用、认证、承诺一律不写，改为“以书面报价为准”。
不写供应商、货源平台、工厂、产地，不写电话（站点联系页有两个业务电话，AI 回答检查会按联系方式拦截，故只放邮箱 partners@voyageseekllc.com）。

## kb-company（COMPANY）关于 VoyageSeek
| 段落 | 来源 |
| --- | --- |
| 1 公司定位、业务方向、服务对象 | about「COMPANY INFORMATION」导语与右侧概况卡（业务方向、服务对象） |
| 2 从商品方向到清晰简报；沟通要点 | about「OUR ROLE」两段 |
| 3 五个品类方向 | about「PRODUCT COVERAGE」 |
| 4 清晰简报、书面条款；公开目录是起点 | about 概况卡「合作方式」与「WHAT WE ORGANIZE」导语 |
| 5 不以模糊承诺替代书面报价 | about「BUYER-FOCUSED INFORMATION」 |
| 6 不提供消费者结账；订单经书面文件成立 | policy「Scope and order terms」第一段；terms「Store status」 |
| 7 提交询盘或发邮件 | contact 导语与邮箱 |

## kb-inquiry-process（PROCESS）如何开始询盘
| 段落 | 来源 |
| --- | --- |
| 1 询盘是起点；表单最快；邮箱 | contact 导语；policy「Scope」 |
| 2 表单字段与必填 / 选填 | inquiry 表单（公司、联系人、邮箱、电话选填、类型、品类、数量选填、市场、留言、同意） |
| 3 询盘类型 | inquiry「Inquiry type」选项（供应商合作一项改称“品牌合作”） |
| 4 有用的简报 | inquiry 侧栏「GOOD TO INCLUDE」 |
| 5–9 四步流程 | about「HOW WE WORK」四步（Share / Review / Confirm / Coordinate） |
| 10 勿填卡号密码 | inquiry 表单脚注 |

## kb-sample（SAMPLE）样品与样品确认
| 段落 | 来源 |
| --- | --- |
| 1 样品先行；费用与周期按商品报价 | 站点 faq-1 |
| 2 定制款确认图稿后打样 | 站点 faq-1；about「Custom programs」 |
| 3 定制款先做样品确认 | 站点 site-flow 第 3 步 |
| 4 出货前按确认样检查；第三方验货；验货方案须写入订单 | 站点 site-terms「验货」；policy「Inspection on arrival」 |
| 5 如何申请样品 | 综合 faq-1 与 about「Share the requirement」（业务员以书面确认，来自 about「Confirm commercial terms」） |

## kb-customization（SAMPLE）定制与起订量
| 段落 | 来源 |
| --- | --- |
| 1 多数商品支持 Logo、颜色、包装定制；先确认可行性 | 站点 faq-2 |
| 2 定制项目：品牌礼品、活动物料、组合礼盒；图稿颜色包装数量 | about「Custom programs」「Customization」 |
| 3 零售标签与平台条码；包装与图稿数量一并沟通 | 站点 site-packaging；about「Custom programs」 |
| 4 起订量取决于商品与定制程度；具体以书面报价为准 | 站点 faq-3；policy「Scope」（适用的起订要求） |
| 5 定制货物通常不退、不一定可取消 | policy「Non-returnable situations」「Changes and cancellations」 |

## kb-packaging-shipping（PACKAGING）包装、运输与交付
| 段落 | 来源 |
| --- | --- |
| 1 包装 | 站点 site-packaging 三行 |
| 2 交付条款 EXW / FOB / CIF / DDP；以报价或订单确认为准 | 站点 site-terms「贸易条款」；policy「Shipping and delivery」 |
| 3 单证 | 站点 site-terms「单证」 |
| 4 时间：按订单确认、预计、快件到海运 | 站点 faq-4；policy「Shipping and delivery」 |
| 5 费用按交付条款分配；网站无固定运费报价 | policy「Freight, duties and taxes」 |
| 6 买方地址、合法进口转售、分批发货 | policy「Shipping and delivery」「Freight, duties and taxes」 |

## kb-trade-terms（TERMS）贸易条款与订单要点
| 段落 | 来源 |
| --- | --- |
| 1 无消费者结账；订单经书面文件 | policy「Scope」；terms「Store status」 |
| 2 订单应写明的事项 | policy「Scope」第一段 |
| 3 产品页是代表性参考；最终以书面报价 | 站点 site-note；policy「Scope」第二段（改写，避免“库存、认证”等断言词） |
| 4 标准框架；书面协议优先 | policy 导语 |
| 5 交付条款与单证 | 站点 site-terms |
| 6 修改取消书面确认；合作项目另有协议 | policy「Changes and cancellations」；terms「Partnerships」 |
| 7 其他事项书面确认 | about「Confirm commercial terms」 |

## kb-payment（TERMS）付款方式
| 段落 | 来源 |
| --- | --- |
| 1 T/T 或 PayPal；生产前定金，出货前尾款 | 站点 site-terms「付款」 |
| 2 定金金额、价格、币种以书面文件为准；无消费者结账价格 | policy「Scope」；terms「Products and pricing」 |
| 3 卡信息由第三方支付服务商处理，不存完整卡号 | terms「Payment」；privacy「Order information」 |
| 4 勿发送卡号密码 | contact 侧栏；inquiry 脚注 |
| 5 退款时间在处理方案获批时确认 | policy「Remedies」 |
| 6 暂无在线结账；向团队索取报价 | terms「Store status」 |

## kb-quotation（TERMS）报价：价格、可供情况与交期
| 段落 | 来源 |
| --- | --- |
| 1 价格、可供情况、交付、定制、售后以书面确认；网站与助手不定价 | about「Confirm commercial terms」；privacy「How we use information」（AI 助手不设价格与条款） |
| 2 价格、币种、运费、关税以报价为准；无固定运费 | policy「Freight, duties and taxes」；terms「Products and pricing」 |
| 3 起订量、生产周期按订单确认 | 站点 faq-3、faq-4 |
| 4 样品费用与周期按商品报价 | 站点 faq-1 |
| 5 产品页是代表性参考 | 站点 site-note；policy「Scope」 |
| 6 如何获取报价；已签报价优先 | inquiry 侧栏；policy 导语 |

## kb-aftersale（AFTERSALE）验货、索赔与退货
| 段落 | 来源 |
| --- | --- |
| 1 到货验货 | policy「Inspection on arrival」 |
| 2 5 个工作日 / 30 个自然日 | policy「Claims and evidence」 |
| 3 提供的材料 | policy「Claims and evidence」第二段；站点 faq-5（照片或视频） |
| 4 处理方式 | policy「Remedies」；站点 faq-5（补发或退款） |
| 5 退货须书面授权 | policy「Returns and authorization」 |
| 6 不适用退货；修改取消 | policy「Non-returnable situations」「Changes and cancellations」 |
| 7 联系邮箱与主题 | policy「Contact」 |

## kb-contact（COMPANY）联系企业合作团队
| 段落 | 来源 |
| --- | --- |
| 1 公司与业务重点 | contact「Company information」 |
| 2 询盘表单与邮箱 | contact 导语与邮箱 |
| 3 三个咨询方向 | contact「Choose an inquiry」（“供应商或品牌合作”改称“品牌合作”）；collections 三项 |
| 4 邮件建议内容 | contact「Helpful information to include」 |
| 5 订单问题写明订单编号 | policy「Contact」 |
| 6 勿发卡信息；聊天可随时转人工 | contact 侧栏；privacy「How we use information」（“you can ask for a person at any time”） |

## 站点内部不一致（文章按较新、较明确的一边写）
- inquiry 页写“前台表单会生成邮件，网站数据库尚未接入保存”，而 privacy 与后台设计都按“表单直接提交到询盘服务”。文章只写“在网站提交买家询盘”，不写提交机制。
- terms 中文版（生效 2026-11-03）仍是“线上零售、服装与家居、即将开放结账”的旧文，英文版（2026-11-23）已是企业交易站口径。文章按英文版与 policy 写。
- terms 英文版仍有消费者式条款（订单是购买要约、付款后取消退款等），与“只经书面文件成立”并存；文章只采用 policy 口径。
- contact 页有两个业务电话，文章不收录（AI 回答检查按联系方式拦截）。terms 的争议邮箱 founder@voyageseekllc.com 也不收录。
