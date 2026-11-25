package com.yuanyuan.chat.domain;

/** 现在能不能由 AI 接待（开关、预算、服务商状态）。单个会话、访客的轮数上限由 ChatWriter 另加。 */
public interface ChatAiAvailability {

    boolean available();
}
