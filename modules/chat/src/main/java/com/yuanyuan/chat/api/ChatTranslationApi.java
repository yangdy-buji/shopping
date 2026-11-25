package com.yuanyuan.chat.api;

import java.util.List;

/**
 * 坐席侧的翻译（调用方 web-admin；设计 22-B2B 贸易站 §7.6）。开关 {@code chat.translate} 关着时不调模型：补译原样返回，预览给 DISABLED。
 * 都会调模型（秒级），不要在事务里调；会话归属与权限由接口层先核对。
 */
public interface ChatTranslationApi {

    /** 打开会话时补译最近的买家与 AI 消息（缺中文译文的，含上次失败的），返回这些消息的最新样子；译不成的带失败标注。 */
    List<ChatMessageView> translateRecent(long sessionId);

    /** 坐席发送前预览给买家的译文；只能是自己正在接待的会话。 */
    Preview preview(long sessionId, long agentId, String text);

    enum PreviewStatus {
        OK,
        /** 与买家页面语言相同，或没有可译的文字。 */
        NOT_NEEDED,
        DISABLED,
        FAILED
    }

    /**
     * @param targetLanguage 买家页面语言 en / zh
     * @param translation 只有 OK 时有值；确认后原样带给 {@link ChatAgentApi#send(long, long, String, String, String)}
     */
    record Preview(PreviewStatus status, String targetLanguage, String translation) {

        @Override
        public String toString() {
            return "Preview[status=" + status + ", targetLanguage=" + targetLanguage + "]";
        }
    }
}
