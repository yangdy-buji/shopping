package com.yuanyuan.web.admin.chat;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityAdminApi.InquiryCard;
import com.yuanyuan.b2b.api.OpportunityAdminApi.OpportunityDetail;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessages;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSummaries;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskTranscript;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatOpportunityChat;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 按商机看原始对话（页面「商机详情」，设计 22-B2B 贸易站 §5.3）：只要商机权限，不要求 chat:agent。可见性由 b2b 判（看不到的商机 404），
 * 会话还须属于这条商机：商机或其询盘关联的、并进来的商机关联的、时间线记过的；别的会话号同样 404。看原文照样写审计。
 */
@Tag(name = "admin-chat")
@RestController
@RequestMapping("/api/admin/v1/b2b/opportunities/{no}/chats")
@RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
class ChatOpportunityAdminController {

    /** 时间线里聊天事件的类型；refId 是会话 id。 */
    private static final Set<String> TIMELINE_CHAT = Set.of("CHAT", "CHAT_SUMMARY");

    private final OpportunityAdminApi opportunities;
    private final ChatSessionQueryApi sessions;
    private final ChatAdminSupport support;

    ChatOpportunityAdminController(
            OpportunityAdminApi opportunities, ChatSessionQueryApi sessions, ChatAdminSupport support) {
        this.opportunities = opportunities;
        this.sessions = sessions;
        this.support = support;
    }

    @Operation(operationId = "b2bOpportunityChats", summary = "这条商机的原始对话（含并进来的、询盘关联的），新的在前；不含正文")
    @GetMapping
    List<ChatOpportunityChat> list(@PathVariable String no, HttpServletRequest http) {
        Set<Long> ids = sessionIds(no, http);
        Map<Long, Integer> counts = sessions.messageCounts(ids);
        SessionPrincipal me = Auth.admin(http);
        return ids.stream()
                .map(sessions::find)
                .flatMap(Optional::stream)
                .sorted(Comparator.comparing(ChatAgentSessionView::lastActivityAt)
                        .reversed())
                .map(v -> new ChatOpportunityChat(support.dto(v, me), counts.getOrDefault(v.id(), 0)))
                .toList();
    }

    @Operation(operationId = "b2bOpportunityChatTranscript", summary = "这条商机的一个对话的原文（序号大于 after，最多 200 条）")
    @GetMapping("/{sessionId}/transcript")
    ResponseEntity<ChatDeskTranscript> transcript(
            @PathVariable String no,
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "0") int after,
            HttpServletRequest http) {
        long sid = open(no, sessionId, http);
        return support.transcript(http, sid, after, ChatDeskAdminController.TRANSCRIPT_LIMIT);
    }

    @Operation(operationId = "b2bOpportunityChatSummaries", summary = "这条商机的一个对话的总结，新的在前（AI 生成，以原文为准）")
    @GetMapping("/{sessionId}/summaries")
    ResponseEntity<ChatDeskSummaries> summaries(
            @PathVariable String no, @PathVariable String sessionId, HttpServletRequest http) {
        return support.summaries(open(no, sessionId, http));
    }

    @Operation(operationId = "b2bOpportunityChatTranslate", summary = "补译这条商机的一个对话最近的买家与 AI 消息（chat.translate 关着时原样返回）")
    @PostMapping("/{sessionId}/translate")
    ResponseEntity<ChatDeskMessages> translate(
            @PathVariable String no, @PathVariable String sessionId, HttpServletRequest http) {
        return support.translate(open(no, sessionId, http));
    }

    /** 核对商机可见、会话属于它，写看原文的审计；返回会话 id。 */
    private long open(String no, String sessionId, HttpServletRequest http) {
        Set<Long> ids = sessionIds(no, http);
        long sid = id(sessionId);
        if (!ids.contains(sid)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        support.openTranscript(http, sid, no);
        return sid;
    }

    /** 先判商机可见（看不到抛 B2B_NOT_FOUND），再收集属于它的会话。 */
    private Set<Long> sessionIds(String no, HttpServletRequest http) {
        SessionPrincipal me = Auth.admin(http);
        OpportunityDetail d = opportunities.get(
                no, new B2bViewer(me.accountId(), me.hasPermission(Permissions.B2B_OPPORTUNITY_LEAD)));
        Set<Long> ids = new LinkedHashSet<>();
        if (d.chatSessionId() != null) {
            ids.add(d.chatSessionId());
        }
        d.inquiries().stream()
                .map(InquiryCard::chatSessionId)
                .filter(Objects::nonNull)
                .forEach(ids::add);
        d.timeline().stream()
                .filter(t -> TIMELINE_CHAT.contains(t.type()) && t.refId() != null)
                .forEach(t -> ids.add(t.refId()));
        sessions.byOpportunity(d.opportunityNo()).forEach(v -> ids.add(v.id()));
        d.mergedFrom().forEach(from -> sessions.byOpportunity(from).forEach(v -> ids.add(v.id())));
        return ids;
    }

    private static long id(String v) {
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
    }
}
