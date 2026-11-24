/**
 * B2B 贸易站（步 1）。设计分页：22-B2B 贸易站（VoyageSeek）§4.1–4.2。
 * 展示类目、商品展示内容（款级双语内容、展示图、跳转）、站点快照发布（去抖、构建、上线确认、回滚）；业务身份固定为 {@code self.voyageseek.2b}，
 * 不经 BizIdentityApi.resolve。价格、库存、供应商与货源链接不进入本模块的任何内容。
 * 依赖随任务逐步加入（user 等；agent 已用于翻译草稿与内容红线），此处只列当前代码实际用到的。
 */
@org.springframework.modulith.ApplicationModule(
        id = "b2b",
        displayName = "B2B 贸易站",
        allowedDependencies = {"config :: api", "product :: api", "agent :: api", "channel-open :: api"})
package com.yuanyuan.b2b;
