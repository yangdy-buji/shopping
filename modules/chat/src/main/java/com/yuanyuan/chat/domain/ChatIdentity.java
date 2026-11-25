package com.yuanyuan.chat.domain;

/** 聊天的业务身份：只服务 B2B 贸易站（chat 不依赖 b2b，与 b2b 的常量同值）。 */
public final class ChatIdentity {

    public static final String CODE = "self.voyageseek.2b";

    private ChatIdentity() {}
}
