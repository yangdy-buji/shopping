/** 消息渠道（邮件 SES、短信 Twilio）。设计分页：12-通知与统计；专题 01-系统交互 §1（channel 的 messaging 子包）；非功能与安全基线 §4（SES 降级）。 */
@org.springframework.modulith.ApplicationModule(
        id = "channel-messaging",
        displayName = "消息渠道（邮件 SES、短信 Twilio）",
        allowedDependencies = {"config :: api"})
package com.yuanyuan.channel.messaging;
