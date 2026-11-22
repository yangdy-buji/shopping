package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.events.agent.InboxItemDecided;
import com.yuanyuan.growth.application.PostGatewayFlow.PublishRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 收件箱驳回的回调（平台 SPI 计划 AI1，platform-spi #565；AGW 遗留 #544 ①）：订阅 {@code agent.InboxItemDecided}，在「待我处理」里驳回
 * {@code post.publish} 时把这一轮提交的帖子从审核中退回草稿（驳回说明记「收件箱驳回」+ 原因码），与帖子页「驳回」效果相同；帖子页驳回本身也会驳回条目，
 * 这时帖子已是草稿，再收到事件什么都不做（幂等）。只读条目的输入（帖子 id 与提交时间），不读依据原文。
 */
@Component
class InboxDecisionListener {

    static final String NOTE_PREFIX = "inbox rejected: ";

    private static final Logger log = LoggerFactory.getLogger(InboxDecisionListener.class);

    private final GrowthGateway gateway;
    private final PostReviewService review;
    private final JsonMapper json = JsonMapper.builder().build();

    InboxDecisionListener(GrowthGateway gateway, PostReviewService review) {
        this.gateway = gateway;
        this.review = review;
    }

    @ApplicationModuleListener
    void on(InboxItemDecided e) {
        if (!"REJECTED".equals(e.decision()) || !GrowthGateway.POST_PUBLISH.equals(e.actionCode())) {
            return;
        }
        InboxItemView item = gateway.inbox().get(Long.parseLong(e.bizNo()));
        PublishRequest input;
        try {
            input = json.readValue(item.inputJson(), PublishRequest.class);
        } catch (JacksonException ex) {
            log.warn("收件箱条目 {} 的 post.publish 输入无法解析，跳过", e.bizNo());
            return;
        }
        String reason = e.rejectReason() == null ? "OTHER" : e.rejectReason();
        String note = item.rejectNote() == null || item.rejectNote().isBlank()
                ? NOTE_PREFIX + reason
                : NOTE_PREFIX + reason + " - " + item.rejectNote();
        review.rejectFromInbox(
                input.postId(), input.submittedAtMs(), note.length() > 500 ? note.substring(0, 500) : note);
    }
}
