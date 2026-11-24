# 电商平台一期整体设计（自营）

- 导出时间：2026-10-31（美国东部时间）
- 2026-11-14 补充：新增分页“供应链（货源与供应商对接）”（总纲下），对应主文档同名分页
- 2026-11-14 补充：新增分页“智能选品”（总纲下，热点发现、AI 分析与上架复盘），对应主文档同名分页
- 2026-11-14 补充：新增分页“引流与流量分析”（总纲下，社媒发布、来源归因与交易漏斗），对应主文档同名分页
- 2026-11-15 补充：新增“子系统联通性评审与优化建议”“AI 驱动的全链路自动化”（总纲下）与“商业能力 SPI 与业务身份规范”（工程与规范下），对应主文档同名分页；供应链、智能选品、引流与流量分析三页已按评审结论回写
- 2026-11-15 补充：实施计划见 [../plans/platform-spi-master.md](../plans/platform-spi-master.md)（主文档“总控执行计划”分页的仓库版本）
- 2026-11-22 补充：平台 SPI 计划的设计变更（platform-spi.md）已回写主文档；主文档独有、找不到出处的改动未带进仓库；合并版按分页重新生成
- 来源：Claude Docs 文档（共 44 个分页），逐页导出为 Markdown
- 合并版：[全部文档合并.md](%E5%85%A8%E9%83%A8%E6%96%87%E6%A1%A3%E5%90%88%E5%B9%B6.md)

## 说明

- 架构图、状态机、时序图等交互式图表在 Markdown 中可能以代码（如 mermaid 代码块）或文字占位呈现，需在支持 mermaid 的查看器中渲染。
- 文档内的页面引用标签、日期与提及标签已保留为文本。
- 交互式图表已导出为 PNG 图片（images/ 目录），原始源码为同名 .jsx 文件（React/SVG）：
  - 总纲：整体架构 — [images/architecture.png](images/architecture.png)（源码 [images/architecture.jsx](images/architecture.jsx)）
  - 交易（购物车·计价·订单）：子单状态机 — [images/trade-order-state.png](images/trade-order-state.png)（源码 [images/trade-order-state.jsx](images/trade-order-state.jsx)）
  - 售后（逆向交易）：售后单状态机 — [images/aftersale-state.png](images/aftersale-state.png)（源码 [images/aftersale-state.jsx](images/aftersale-state.jsx)）
  - 履约与物流：自动发货流程 — [images/auto-shipping-flow.png](images/auto-shipping-flow.png)（源码 [images/auto-shipping-flow.jsx](images/auto-shipping-flow.jsx)）
  - 虚拟商品与租赁：订阅状态机 — [images/subscription-state.png](images/subscription-state.png)（源码 [images/subscription-state.jsx](images/subscription-state.jsx)）
  - 供应链（货源与供应商对接）：模块架构 — [images/supply-architecture.png](images/supply-architecture.png)（源码 [images/supply-architecture.jsx](images/supply-architecture.jsx)）
  - 供应链（货源与供应商对接）：采购单状态机 — [images/supply-po-state-machine.png](images/supply-po-state-machine.png)（源码 [images/supply-po-state-machine.jsx](images/supply-po-state-machine.jsx)）
  - 智能选品：每日选品流水线 — [images/selection-pipeline.png](images/selection-pipeline.png)（源码 [images/selection-pipeline.jsx](images/selection-pipeline.jsx)）
  - 引流与流量分析：整体链路 — [images/growth-architecture.png](images/growth-architecture.png)（源码 [images/growth-architecture.jsx](images/growth-architecture.jsx)）

## 分页目录

- [总纲](01-%E6%80%BB%E7%BA%B2/00-%E6%80%BB%E7%BA%B2.md)
  - [用户、商家与权限](01-%E6%80%BB%E7%BA%B2/01-%E7%94%A8%E6%88%B7%E3%80%81%E5%95%86%E5%AE%B6%E4%B8%8E%E6%9D%83%E9%99%90.md)
  - [一期实施计划](01-%E6%80%BB%E7%BA%B2/02-%E4%B8%80%E6%9C%9F%E5%AE%9E%E6%96%BD%E8%AE%A1%E5%88%92.md)
  - [商品（产品库与商家商品）](01-%E6%80%BB%E7%BA%B2/03-%E5%95%86%E5%93%81%EF%BC%88%E4%BA%A7%E5%93%81%E5%BA%93%E4%B8%8E%E5%95%86%E5%AE%B6%E5%95%86%E5%93%81%EF%BC%89/00-%E5%95%86%E5%93%81%EF%BC%88%E4%BA%A7%E5%93%81%E5%BA%93%E4%B8%8E%E5%95%86%E5%AE%B6%E5%95%86%E5%93%81%EF%BC%89.md)
    - [Agent 发品与发品协议](01-%E6%80%BB%E7%BA%B2/03-%E5%95%86%E5%93%81%EF%BC%88%E4%BA%A7%E5%93%81%E5%BA%93%E4%B8%8E%E5%95%86%E5%AE%B6%E5%95%86%E5%93%81%EF%BC%89/01-Agent%20%E5%8F%91%E5%93%81%E4%B8%8E%E5%8F%91%E5%93%81%E5%8D%8F%E8%AE%AE.md)
    - [价格模型](01-%E6%80%BB%E7%BA%B2/03-%E5%95%86%E5%93%81%EF%BC%88%E4%BA%A7%E5%93%81%E5%BA%93%E4%B8%8E%E5%95%86%E5%AE%B6%E5%95%86%E5%93%81%EF%BC%89/02-%E4%BB%B7%E6%A0%BC%E6%A8%A1%E5%9E%8B.md)
  - [库存与仓储](01-%E6%80%BB%E7%BA%B2/04-%E5%BA%93%E5%AD%98%E4%B8%8E%E4%BB%93%E5%82%A8.md)
  - [搜索与导购](01-%E6%80%BB%E7%BA%B2/05-%E6%90%9C%E7%B4%A2%E4%B8%8E%E5%AF%BC%E8%B4%AD.md)
  - [交易（购物车·计价·订单）](01-%E6%80%BB%E7%BA%B2/06-%E4%BA%A4%E6%98%93%EF%BC%88%E8%B4%AD%E7%89%A9%E8%BD%A6%C2%B7%E8%AE%A1%E4%BB%B7%C2%B7%E8%AE%A2%E5%8D%95%EF%BC%89.md)
  - [售后（逆向交易）](01-%E6%80%BB%E7%BA%B2/07-%E5%94%AE%E5%90%8E%EF%BC%88%E9%80%86%E5%90%91%E4%BA%A4%E6%98%93%EF%BC%89.md)
  - [支付](01-%E6%80%BB%E7%BA%B2/08-%E6%94%AF%E4%BB%98.md)
  - [资金与结算](01-%E6%80%BB%E7%BA%B2/09-%E8%B5%84%E9%87%91%E4%B8%8E%E7%BB%93%E7%AE%97.md)
  - [营销与优惠](01-%E6%80%BB%E7%BA%B2/10-%E8%90%A5%E9%94%80%E4%B8%8E%E4%BC%98%E6%83%A0.md)
  - [履约与物流](01-%E6%80%BB%E7%BA%B2/11-%E5%B1%A5%E7%BA%A6%E4%B8%8E%E7%89%A9%E6%B5%81.md)
  - [供应链（货源与供应商对接）](01-%E6%80%BB%E7%BA%B2/17-%E4%BE%9B%E5%BA%94%E9%93%BE%EF%BC%88%E8%B4%A7%E6%BA%90%E4%B8%8E%E4%BE%9B%E5%BA%94%E5%95%86%E5%AF%B9%E6%8E%A5%EF%BC%89.md)
  - [智能选品](01-%E6%80%BB%E7%BA%B2/18-%E6%99%BA%E8%83%BD%E9%80%89%E5%93%81.md)
  - [引流与流量分析](01-%E6%80%BB%E7%BA%B2/19-%E5%BC%95%E6%B5%81%E4%B8%8E%E6%B5%81%E9%87%8F%E5%88%86%E6%9E%90.md)
  - [子系统联通性评审与优化建议](01-%E6%80%BB%E7%BA%B2/20-%E5%AD%90%E7%B3%BB%E7%BB%9F%E8%81%94%E9%80%9A%E6%80%A7%E8%AF%84%E5%AE%A1%E4%B8%8E%E4%BC%98%E5%8C%96%E5%BB%BA%E8%AE%AE.md)
  - [AI 驱动的全链路自动化](01-%E6%80%BB%E7%BA%B2/21-AI%20%E9%A9%B1%E5%8A%A8%E7%9A%84%E5%85%A8%E9%93%BE%E8%B7%AF%E8%87%AA%E5%8A%A8%E5%8C%96.md)
  - [B2B 贸易站（VoyageSeek）](01-%E6%80%BB%E7%BA%B2/22-B2B%20%E8%B4%B8%E6%98%93%E7%AB%99%EF%BC%88VoyageSeek%EF%BC%89.md)
  - [通知与统计](01-%E6%80%BB%E7%BA%B2/12-%E9%80%9A%E7%9F%A5%E4%B8%8E%E7%BB%9F%E8%AE%A1.md)
  - [客服（咨询、投诉与纠纷）](01-%E6%80%BB%E7%BA%B2/13-%E5%AE%A2%E6%9C%8D%EF%BC%88%E5%92%A8%E8%AF%A2%E3%80%81%E6%8A%95%E8%AF%89%E4%B8%8E%E7%BA%A0%E7%BA%B7%EF%BC%89.md)
  - [评价（一期迭代 1）](01-%E6%80%BB%E7%BA%B2/14-%E8%AF%84%E4%BB%B7%EF%BC%88%E4%B8%80%E6%9C%9F%E8%BF%AD%E4%BB%A3%201%EF%BC%89.md)
  - [跨领域专题](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/00-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98.md)
    - [系统交互（应用与调用链）](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/01-%E7%B3%BB%E7%BB%9F%E4%BA%A4%E4%BA%92%EF%BC%88%E5%BA%94%E7%94%A8%E4%B8%8E%E8%B0%83%E7%94%A8%E9%93%BE%EF%BC%89.md)
    - [交易流程定制](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/02-%E4%BA%A4%E6%98%93%E6%B5%81%E7%A8%8B%E5%AE%9A%E5%88%B6.md)
    - [交易流程事件](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/03-%E4%BA%A4%E6%98%93%E6%B5%81%E7%A8%8B%E4%BA%8B%E4%BB%B6.md)
    - [价格与金额一致性](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/04-%E4%BB%B7%E6%A0%BC%E4%B8%8E%E9%87%91%E9%A2%9D%E4%B8%80%E8%87%B4%E6%80%A7.md)
    - [废单与资源补偿](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/05-%E5%BA%9F%E5%8D%95%E4%B8%8E%E8%B5%84%E6%BA%90%E8%A1%A5%E5%81%BF.md)
    - [模型扩展与打标](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/06-%E6%A8%A1%E5%9E%8B%E6%89%A9%E5%B1%95%E4%B8%8E%E6%89%93%E6%A0%87.md)
    - [交易场景走查](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/07-%E4%BA%A4%E6%98%93%E5%9C%BA%E6%99%AF%E8%B5%B0%E6%9F%A5.md)
    - [超时与定时任务](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/08-%E8%B6%85%E6%97%B6%E4%B8%8E%E5%AE%9A%E6%97%B6%E4%BB%BB%E5%8A%A1.md)
    - [结算页与购物车组件化协议](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/09-%E7%BB%93%E7%AE%97%E9%A1%B5%E4%B8%8E%E8%B4%AD%E7%89%A9%E8%BD%A6%E7%BB%84%E4%BB%B6%E5%8C%96%E5%8D%8F%E8%AE%AE.md)
    - [交易状态机与钱货一致性](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/10-%E4%BA%A4%E6%98%93%E7%8A%B6%E6%80%81%E6%9C%BA%E4%B8%8E%E9%92%B1%E8%B4%A7%E4%B8%80%E8%87%B4%E6%80%A7.md)
    - [虚拟商品与租赁](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/11-%E8%99%9A%E6%8B%9F%E5%95%86%E5%93%81%E4%B8%8E%E7%A7%9F%E8%B5%81.md)
    - [非标品（二期，一期预留）](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/12-%E9%9D%9E%E6%A0%87%E5%93%81%EF%BC%88%E4%BA%8C%E6%9C%9F%EF%BC%8C%E4%B8%80%E6%9C%9F%E9%A2%84%E7%95%99%EF%BC%89.md)
    - [赠品（买赠）](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/13-%E8%B5%A0%E5%93%81%EF%BC%88%E4%B9%B0%E8%B5%A0%EF%BC%89.md)
    - [防恶意占库存与限购](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/14-%E9%98%B2%E6%81%B6%E6%84%8F%E5%8D%A0%E5%BA%93%E5%AD%98%E4%B8%8E%E9%99%90%E8%B4%AD.md)
    - [增值服务（送装与安装）](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/15-%E5%A2%9E%E5%80%BC%E6%9C%8D%E5%8A%A1%EF%BC%88%E9%80%81%E8%A3%85%E4%B8%8E%E5%AE%89%E8%A3%85%EF%BC%89.md)
    - [隐私与合规（美国）](01-%E6%80%BB%E7%BA%B2/15-%E8%B7%A8%E9%A2%86%E5%9F%9F%E4%B8%93%E9%A2%98/16-%E9%9A%90%E7%A7%81%E4%B8%8E%E5%90%88%E8%A7%84%EF%BC%88%E7%BE%8E%E5%9B%BD%EF%BC%89.md)
  - [工程与规范](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/00-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83.md)
    - [工程与交付规范](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/01-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E4%BA%A4%E4%BB%98%E8%A7%84%E8%8C%83.md)
    - [API 与鉴权规范](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/02-API%20%E4%B8%8E%E9%89%B4%E6%9D%83%E8%A7%84%E8%8C%83.md)
    - [买家端前端架构](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/03-%E4%B9%B0%E5%AE%B6%E7%AB%AF%E5%89%8D%E7%AB%AF%E6%9E%B6%E6%9E%84.md)
    - [非功能与安全基线](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/04-%E9%9D%9E%E5%8A%9F%E8%83%BD%E4%B8%8E%E5%AE%89%E5%85%A8%E5%9F%BA%E7%BA%BF.md)
    - [商业能力 SPI 与业务身份规范](01-%E6%80%BB%E7%BA%B2/16-%E5%B7%A5%E7%A8%8B%E4%B8%8E%E8%A7%84%E8%8C%83/05-%E5%95%86%E4%B8%9A%E8%83%BD%E5%8A%9B%20SPI%20%E4%B8%8E%E4%B8%9A%E5%8A%A1%E8%BA%AB%E4%BB%BD%E8%A7%84%E8%8C%83.md)
- [角色与交互](02-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92/00-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92.md)
  - [买家端](02-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92/01-%E4%B9%B0%E5%AE%B6%E7%AB%AF.md)
  - [管理后台（一期）](02-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92/02-%E7%AE%A1%E7%90%86%E5%90%8E%E5%8F%B0%EF%BC%88%E4%B8%80%E6%9C%9F%EF%BC%89.md)
  - [商家端（二期）](02-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92/03-%E5%95%86%E5%AE%B6%E7%AB%AF%EF%BC%88%E4%BA%8C%E6%9C%9F%EF%BC%89.md)
  - [领域覆盖校验](02-%E8%A7%92%E8%89%B2%E4%B8%8E%E4%BA%A4%E4%BA%92/04-%E9%A2%86%E5%9F%9F%E8%A6%86%E7%9B%96%E6%A0%A1%E9%AA%8C.md)
