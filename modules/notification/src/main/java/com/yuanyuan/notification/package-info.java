/** 通知。设计分页：12-通知与统计。 */
@org.springframework.modulith.ApplicationModule(
        id = "notification",
        displayName = "通知",
        allowedDependencies = {"config :: api", "user :: api", "merchant :: api", "channel-messaging :: api"})
package com.yuanyuan.notification;
