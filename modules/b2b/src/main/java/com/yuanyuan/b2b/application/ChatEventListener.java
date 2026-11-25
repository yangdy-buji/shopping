package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.OpportunityRow;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.chat.ChatActivity;
import com.yuanyuan.events.chat.ChatHandoffRequested;
import com.yuanyuan.events.chat.ChatSessionClosed;
import com.yuanyuan.events.chat.ChatSummaryReady;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 聊天往来：顺延联系人与商机的最后往来；有商机的会话把转人工、关闭、总结新版本记进时间线（不带正文，正文经 chat.api 取）。 */
@Component("b2bChatEventListener")
class ChatEventListener {

    static final String TYPE = "CHAT";
    static final String SUMMARY_TYPE = "CHAT_SUMMARY";
    private static final String CONSUMER = "b2b.chat-timeline";
    private static final int MAX_MERGE_HOPS = 10;

    private final ConsumedEventGuard guard;
    private final OpportunityRepository opportunities;
    private final ContactRepository contacts;
    private final IdGenerator ids;

    ChatEventListener(
            ConsumedEventGuard guard,
            OpportunityRepository opportunities,
            ContactRepository contacts,
            IdGenerator ids) {
        this.guard = guard;
        this.opportunities = opportunities;
        this.contacts = contacts;
        this.ids = ids;
    }

    /** 只往后推，重复收到没有影响。加锁顺序：联系人 → 商机。 */
    @ApplicationModuleListener
    void on(ChatActivity e) {
        LocalDateTime at = utc(e.occurredAt());
        if (e.contactId() != null) {
            contacts.touch(e.contactId(), at);
        }
        kept(e.opportunityNo()).ifPresent(o -> opportunities.touch(o.id(), at));
    }

    @ApplicationModuleListener
    void on(ChatHandoffRequested e) {
        timeline(
                TYPE,
                e.eventId(),
                e.bizNo(),
                e.occurredAt(),
                e.opportunityNo(),
                Map.of("action", "HANDOFF", "reason", e.reason(), "queued", String.valueOf(e.queued())));
    }

    @ApplicationModuleListener
    void on(ChatSessionClosed e) {
        timeline(
                TYPE,
                e.eventId(),
                e.bizNo(),
                e.occurredAt(),
                e.opportunityNo(),
                Map.of("action", "CLOSED", "reason", e.reason(), "lastSeq", String.valueOf(e.lastSeq())));
    }

    @ApplicationModuleListener
    void on(ChatSummaryReady e) {
        timeline(
                SUMMARY_TYPE,
                e.eventId(),
                e.bizNo(),
                e.occurredAt(),
                e.opportunityNo(),
                Map.of("versionNo", String.valueOf(e.versionNo()), "uptoSeq", String.valueOf(e.uptoSeq())));
    }

    private void timeline(
            String type, String eventId, String sessionId, Instant at, String opportunityNo, Map<String, String> meta) {
        if (opportunityNo == null || !guard.firstTime(eventId, CONSUMER)) {
            return;
        }
        kept(opportunityNo)
                .ifPresent(o -> opportunities.insertEvent(
                        ids.nextId(),
                        o.id(),
                        type,
                        "SYSTEM",
                        null,
                        Long.parseLong(sessionId),
                        null,
                        null,
                        B2bJson.JSON.writeValueAsString(new TreeMap<>(meta)),
                        null,
                        utc(at)));
    }

    /** 被合并过的跟到保留的一条。 */
    private Optional<OpportunityRow> kept(String opportunityNo) {
        if (opportunityNo == null) {
            return Optional.empty();
        }
        Optional<OpportunityRow> o = opportunities.findByNo(opportunityNo);
        for (int i = 0; i < MAX_MERGE_HOPS && o.isPresent() && o.get().mergedInto() != null; i++) {
            o = opportunities.lock(o.get().mergedInto());
        }
        return o;
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
