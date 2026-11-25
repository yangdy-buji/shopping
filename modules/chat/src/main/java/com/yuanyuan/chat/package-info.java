/**
 * 在线聊天（B2B 步 3）。设计分页：22-B2B 贸易站（VoyageSeek）§6、§7。
 * 会话、路由、消息、AI 接待与翻译；不依赖 b2b，也不依赖 channel-open（建会话的人机验证由 web-b2b 先调 b2b）。
 * 依赖随任务逐步加入（步 4 加 agent），此处只列当前代码实际用到的。
 */
@org.springframework.modulith.ApplicationModule(
        id = "chat",
        displayName = "在线聊天",
        allowedDependencies = {"notification :: api", "user :: api"})
package com.yuanyuan.chat;
