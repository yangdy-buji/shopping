package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatAgentAction;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatFollowupReason;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursSetting;
import com.yuanyuan.chat.api.ChatPresenceApi.DayHours;
import com.yuanyuan.chat.api.ChatPresenceApi.Presence;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionQueryApi.SessionEvent;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSystemCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 坐席台的出入参：id 一律字符串；列表与会话不含正文与联系方式。 */
final class ChatAdminDtos {

    private ChatAdminDtos() {}

    /** @param actions 当前员工能做的事（领域给出，页面按它显示按钮） */
    record ChatDeskSession(
            String id,
            String sessionNo,
            ChatSessionStatus status,
            String language,
            @Schema(nullable = true) String page,
            @Schema(nullable = true) String listingSlug,
            List<String> listSlugs,
            @Schema(nullable = true) String agentId,
            @Schema(nullable = true) String agentName,
            boolean signedIn,
            boolean contactSubmitted,
            @Schema(nullable = true) String opportunityNo,
            boolean needsFollowup,
            @Schema(nullable = true) ChatFollowupReason followupReason,
            @Schema(nullable = true) Instant followupAt,
            @Schema(nullable = true) Instant waitDeadlineAt,
            @Schema(nullable = true) Instant unansweredSince,
            boolean buyerOnline,
            int lastSeq,
            Instant lastActivityAt,
            Instant createdAt,
            @Schema(nullable = true) Instant closedAt,
            int version,
            List<ChatAgentAction> actions) {

        static ChatDeskSession of(ChatAgentSessionView v, Collection<ChatAgentAction> actions) {
            return new ChatDeskSession(
                    Long.toString(v.id()),
                    v.sessionNo(),
                    v.status(),
                    v.language(),
                    v.page(),
                    v.listingSlug(),
                    v.listSlugs(),
                    str(v.agentId()),
                    v.agentName(),
                    v.contactId() != null,
                    v.contactSubmitted(),
                    v.opportunityNo(),
                    v.needsFollowup(),
                    v.followupReason(),
                    v.followupAt(),
                    v.waitDeadlineAt(),
                    v.unansweredSince(),
                    v.buyerOnline(),
                    v.lastSeq(),
                    v.lastActivityAt(),
                    v.createdAt(),
                    v.closedAt(),
                    v.version(),
                    List.copyOf(actions));
        }
    }

    record ChatDeskCitation(String refNo, String slug, Map<String, String> title) {}

    /** @param clientMessageId 只有坐席消息有（自己发的那条去重用） */
    record ChatDeskMessage(
            int seq,
            ChatSender sender,
            @Schema(nullable = true) ChatSystemCode systemCode,
            String text,
            String language,
            Map<String, String> translations,
            @Schema(nullable = true) String originalText,
            List<ChatDeskCitation> citations,
            Instant createdAt,
            @Schema(nullable = true) String clientMessageId,
            @Schema(nullable = true) String agentId,
            @Schema(nullable = true) String agentName) {

        static ChatDeskMessage of(ChatMessageView m, String agentName) {
            return new ChatDeskMessage(
                    m.seq(),
                    m.sender(),
                    m.systemCode(),
                    m.text(),
                    m.language(),
                    m.translations(),
                    m.originalText(),
                    m.citations().stream()
                            .map(c -> new ChatDeskCitation(c.refNo(), c.slug(), c.title()))
                            .toList(),
                    m.createdAt(),
                    m.sender() == ChatSender.AGENT ? m.clientMessageId() : null,
                    str(m.agentId()),
                    agentName);
        }

        /** 不输出正文与译文。 */
        @Override
        public String toString() {
            return "ChatDeskMessage[seq=" + seq + ", sender=" + sender + "]";
        }
    }

    record ChatDeskTranscript(List<ChatDeskMessage> items, ChatDeskSession session) {}

    /** @param messageCount 买家、AI、坐席说的话的条数（不含系统消息） */
    record ChatOpportunityChat(ChatDeskSession session, int messageCount) {}

    /** @param items 这个队列最靠前的若干条 */
    record ChatDeskQueue(List<ChatDeskSession> items, long total) {}

    /** @param enabled 开关 chat.enabled */
    record ChatDeskOverview(
            boolean enabled,
            ChatDeskQueue waiting,
            ChatDeskQueue mine,
            ChatDeskQueue followup,
            ChatDeskQueue ai,
            ChatDeskQueue message) {}

    /** 联系人掩码；没有登录或查不到为 null。 */
    record ChatDeskContact(String name, String email, boolean verified) {}

    record ChatDeskListing(
            String slug,
            @Schema(nullable = true) String refNo,
            @Schema(nullable = true) String titleZh,
            @Schema(nullable = true) String titleEn) {}

    record ChatDeskEvent(
            String type,
            @Schema(nullable = true) ChatSessionStatus from,
            @Schema(nullable = true) ChatSessionStatus to,
            @Schema(nullable = true) String reason,
            ChatSender actor,
            @Schema(nullable = true) String actorName,
            Instant at) {

        static ChatDeskEvent of(SessionEvent e, String actorName) {
            return new ChatDeskEvent(e.type(), e.from(), e.to(), e.reason(), e.actor(), actorName, e.at());
        }
    }

    /** @param listings 当前商品与选品清单里能查到的商品（查不到的只有 slug） */
    record ChatDeskDetail(
            ChatDeskSession session,
            @Schema(nullable = true) ChatDeskContact contact,
            List<ChatDeskListing> listings,
            List<ChatDeskEvent> events) {}

    record ChatDeskSendRequest(String clientMessageId, String text) {

        @Override
        public String toString() {
            return "ChatDeskSendRequest[clientMessageId=" + clientMessageId + "]";
        }
    }

    record ChatDeskTransferRequest(@NotBlank String agentId) {}

    record ChatPresenceItem(
            String agentId,
            @Schema(nullable = true) String name,
            ChatPresenceStatus status,
            int serving,
            int capacity,
            boolean available) {

        static ChatPresenceItem of(Presence p, String name) {
            return new ChatPresenceItem(
                    Long.toString(p.agentId()), name, p.status(), p.serving(), p.capacity(), p.available());
        }
    }

    /** @param enabled 开关 chat.enabled */
    record ChatMyPresence(boolean enabled, ChatPresenceStatus status, int serving, int capacity) {}

    record ChatPresenceRequest(@NotNull ChatPresenceStatus status) {}

    record ChatDayHours(String day, String open, String close) {}

    record ChatBusinessHoursItem(String timezone, List<ChatDayHours> days, List<String> holidays) {

        static ChatBusinessHoursItem of(BusinessHoursSetting s) {
            return s == null
                    ? null
                    : new ChatBusinessHoursItem(
                            s.timezone(),
                            s.days().stream()
                                    .map(d -> new ChatDayHours(d.day(), d.open(), d.close()))
                                    .toList(),
                            s.holidays());
        }

        BusinessHoursSetting toApi() {
            return new BusinessHoursSetting(
                    timezone,
                    days == null
                            ? List.of()
                            : days.stream()
                                    // 空元素按缺字段处理，由领域校验成 400
                                    .map(d -> d == null
                                            ? new DayHours(null, null, null)
                                            : new DayHours(d.day(), d.open(), d.close()))
                                    .toList(),
                    holidays == null
                            ? List.of()
                            : holidays.stream().map(h -> h == null ? "" : h).toList());
        }
    }

    /** @param hours null = 不展示接待时间 */
    record ChatSettingsItem(@Schema(nullable = true) ChatBusinessHoursItem hours, int version) {}

    record ChatSettingsRequest(
            @Schema(nullable = true) ChatBusinessHoursItem hours,
            @NotNull Integer version) {}

    static String str(Long id) {
        return id == null ? null : Long.toString(id);
    }
}
