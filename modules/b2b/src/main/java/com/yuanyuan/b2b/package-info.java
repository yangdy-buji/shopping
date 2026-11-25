/**
 * B2B 贸易站。设计分页：22-B2B 贸易站（VoyageSeek）§4–§5。
 * 展示类目、商品展示内容（款级双语内容、展示图、跳转）、站点快照发布（去抖、构建、上线确认、回滚）；业务身份固定为 {@code self.voyageseek.2b}，
 * 不经 BizIdentityApi.resolve。价格、库存、供应商与货源链接不进入本模块的任何内容。
 * 采购商、询盘、商机（步 2，§5）：联系方式与访客写的文字密文落库；发信经 notification，员工与风控经 user。
 * 依赖随任务逐步加入，此处只列当前代码实际用到的。
 */
@org.springframework.modulith.ApplicationModule(
        id = "b2b",
        displayName = "B2B 贸易站",
        allowedDependencies = {
            "config :: api",
            "product :: api",
            "agent :: api",
            "channel-open :: api",
            "user :: api",
            "notification :: api",
            "chat :: api"
        })
package com.yuanyuan.b2b;
