/** Webhook /webhooks/…。设计分页：API 与鉴权规范 §10；专题 01-系统交互。 */
@org.springframework.modulith.ApplicationModule(
        id = "web-hook",
        displayName = "Webhook /webhooks/…",
        allowedDependencies = {
            "config :: api",
            "channel-payment :: api",
            "channel-logistics :: api",
            "channel-open :: api",
            "channel-messaging :: api",
            "supply :: api"
        })
package com.yuanyuan.web.hook;
