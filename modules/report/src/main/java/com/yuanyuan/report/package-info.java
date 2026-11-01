/** 统计报表。设计分页：12-通知与统计。 */
@org.springframework.modulith.ApplicationModule(
        id = "report",
        displayName = "统计报表",
        allowedDependencies = {"config :: api", "user :: api", "merchant :: api", "channel-messaging :: api"})
package com.yuanyuan.report;
