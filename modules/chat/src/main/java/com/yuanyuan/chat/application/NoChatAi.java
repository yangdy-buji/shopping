package com.yuanyuan.chat.application;

import com.yuanyuan.chat.domain.ChatAiAvailability;
import org.springframework.stereotype.Component;

/** 步 3 没有 AI 接待；步 4 换成真实判定并删除本类。 */
@Component
class NoChatAi implements ChatAiAvailability {

    @Override
    public boolean available() {
        return false;
    }
}
