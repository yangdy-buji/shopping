/** 第三方渠道（客服工具等）。设计分页：13-客服；专题 01-系统交互。 */
@org.springframework.modulith.ApplicationModule(
        id = "channel-open",
        displayName = "第三方渠道（客服工具等）",
        allowedDependencies = {"config :: api"})
package com.yuanyuan.channel.open;
