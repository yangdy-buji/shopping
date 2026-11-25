package com.yuanyuan.web.admin.chat;

import static com.yuanyuan.web.admin.chat.ChatAdminSupport.sessionId;

import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingQuery;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatAiAdminApi;
import com.yuanyuan.chat.api.ChatContactDirectory;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.api.ChatSessionQueryApi.DeskQueue;
import com.yuanyuan.chat.api.ChatSessionQueryApi.SessionFilter;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.chat.api.ChatTranslationApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskAi;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskContact;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskDetail;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskEvent;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskListing;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessage;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskMessages;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskOverview;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskPreview;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskPreviewRequest;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskQueue;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSendRequest;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSession;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskSummaries;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskTranscript;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatDeskTransferRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * 坐席台（页面「B2B → 在线接待」，设计 22-B2B 贸易站 §6）。读 chat:agent 或 chat:manage；接待动作 chat:agent。
 * 下行 SSE 的路径要与网关模板里的正则一致（/api/admin/v1/chat/sessions/{id}/events），否则会被缓冲。
 */
@Tag(name = "admin-chat")
@RestController
@RequestMapping("/api/admin/v1/chat")
class ChatDeskAdminController {

    /** 每个队列最多带回的会话数。 */
    private static final int QUEUE_SIZE = 50;

    static final int TRANSCRIPT_LIMIT = 200;
    private static final int LISTING_PAGES = 5;
    private static final int KEYWORD_MAX = 100;

    /** 比服务端单连接时长（10 分钟）略长，正常情况下由服务端先结束。 */
    private static final long EMITTER_TIMEOUT_MS = Duration.ofMinutes(11).toMillis();

    private final ChatAgentApi agents;
    private final ChatSessionQueryApi sessions;
    private final ChatAiAdminApi ai;
    private final ChatTranslationApi translations;
    private final ObjectProvider<ChatContactDirectory> contacts;
    private final ListingAdminApi listings;
    private final ChatAdminSupport support;
    private final JsonMapper json;

    ChatDeskAdminController(
            ChatAgentApi agents,
            ChatSessionQueryApi sessions,
            ChatAiAdminApi ai,
            ChatTranslationApi translations,
            ObjectProvider<ChatContactDirectory> contacts,
            ListingAdminApi listings,
            ChatAdminSupport support,
            JsonMapper json) {
        this.agents = agents;
        this.sessions = sessions;
        this.ai = ai;
        this.translations = translations;
        this.contacts = contacts;
        this.listings = listings;
        this.support = support;
        this.json = json;
    }

    // ---------------------------------------------------------------- 队列与历史

    @Operation(operationId = "chatDesk", summary = "坐席台各队列（排队、我接待的、待跟进、AI 接待、留言）与总数；页面每 5 秒取一次")
    @GetMapping("/desk")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ChatDeskOverview desk(HttpServletRequest http) {
        SessionPrincipal me = Auth.admin(http);
        return new ChatDeskOverview(
                support.enabled(),
                queue(DeskQueue.WAITING, me),
                queue(DeskQueue.MINE, me),
                queue(DeskQueue.FOLLOWUP, me),
                queue(DeskQueue.AI, me),
                queue(DeskQueue.MESSAGE, me));
    }

    private ChatDeskQueue queue(DeskQueue queue, SessionPrincipal me) {
        PageResult<ChatAgentSessionView> p = sessions.desk(queue, me.accountId(), new PageQuery(1, QUEUE_SIZE));
        return new ChatDeskQueue(p.items().stream().map(v -> support.dto(v, me)).toList(), p.total());
    }

    @Operation(operationId = "chatSessions", summary = "历史会话（新到旧；关键词只搜掩码文）。没有 chat:manage 的只看自己接待过的；from / to 按最后活动时间")
    @GetMapping("/sessions")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    PageResult<ChatDeskSession> search(
            @RequestParam(required = false) ChatSessionStatus status,
            @RequestParam(required = false) Boolean needsFollowup,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        if (keyword != null && keyword.length() > KEYWORD_MAX) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        SessionPrincipal me = Auth.admin(http);
        Long agentId = mine || !me.hasPermission(Permissions.CHAT_MANAGE) ? Long.valueOf(me.accountId()) : null;
        return sessions.search(
                        new SessionFilter(status, needsFollowup, agentId, keyword, from, to), new PageQuery(page, size))
                .map(v -> support.dto(v, me));
    }

    // ---------------------------------------------------------------- 一个会话

    @Operation(operationId = "chatSession", summary = "会话与买家上下文（商品、选品清单、联系人掩码、处理留痕）；不含正文")
    @GetMapping("/sessions/{id}")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ResponseEntity<ChatDeskDetail> session(@PathVariable String id, HttpServletRequest http) {
        ChatAgentSessionView v = support.find(sessionId(id));
        ChatAdminSupport.Names names = support.names();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ChatDeskDetail(
                        support.dto(v, Auth.admin(http)),
                        contact(v),
                        listings(v),
                        sessions.events(v.id()).stream()
                                .map(e -> ChatDeskEvent.of(e, names.of(e.actorId())))
                                .toList(),
                        ChatDeskAi.of(ai.sessionAi(v.id()))));
    }

    /**
     * 原文：序号大于 after（升序，最多 200 条）。坐席台首屏、断线补齐、SSE 不可用时的轮询都用它；AI 与商机侧（T14、T8）也读它。
     * 看自己没接待过的会话写审计 chat:transcript:view。
     *
     * <p>只有商机权限的员工按商机看，走 {@link ChatOpportunityAdminController}。不要把 b2b:opportunity 加进这里的权限（任一即可）：那样任何业务员
     * 都能读任意会话。
     */
    @Operation(operationId = "chatTranscript", summary = "会话原文（序号大于 after，最多 200 条）与会话")
    @GetMapping("/sessions/{id}/transcript")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ResponseEntity<ChatDeskTranscript> transcript(
            @PathVariable String id,
            @RequestParam(defaultValue = "0") int after,
            @RequestParam(defaultValue = "200") int limit,
            HttpServletRequest http) {
        long sid = sessionId(id);
        support.openTranscript(http, sid);
        return support.transcript(http, sid, after, Math.clamp(limit, 1, TRANSCRIPT_LIMIT));
    }

    @Operation(operationId = "chatSummaries", summary = "会话总结的全部版本，新的在前（AI 生成，以原文为准）；权限与审计同原文")
    @GetMapping("/sessions/{id}/summaries")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ResponseEntity<ChatDeskSummaries> summaries(@PathVariable String id, HttpServletRequest http) {
        long sid = sessionId(id);
        support.openTranscript(http, sid);
        return support.summaries(sid);
    }

    /** 会调模型（秒级，最多 25 秒）；chat.translate 关着时不调、原样返回。 */
    @Operation(operationId = "chatTranslate", summary = "补译最近的买家与 AI 消息，返回这些消息的最新样子；权限与审计同原文")
    @PostMapping("/sessions/{id}/translate")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ResponseEntity<ChatDeskMessages> translate(@PathVariable String id, HttpServletRequest http) {
        long sid = sessionId(id);
        support.openTranscript(http, sid);
        return support.translate(sid);
    }

    @Operation(operationId = "chatPreview", summary = "发送前预览给买家的译文（只能是自己正在接待的会话）")
    @PostMapping("/sessions/{id}/messages/preview")
    @RequirePermission(Permissions.CHAT_AGENT)
    ResponseEntity<ChatDeskPreview> preview(
            @PathVariable String id, @RequestBody ChatDeskPreviewRequest req, HttpServletRequest http) {
        support.requireEnabled();
        ChatTranslationApi.Preview p =
                translations.preview(sessionId(id), Auth.admin(http).accountId(), req.text());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ChatDeskPreview(p.status(), p.targetLanguage(), p.translation()));
    }

    @Operation(
            operationId = "chatSessionEvents",
            summary = "下行 SSE：event message（id 为 seq）、session、ping；10 分钟正常结束，客户端带 after 或 Last-Event-ID 重连")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE, schema = @Schema(type = "string")))
    @GetMapping(path = "/sessions/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    ResponseEntity<SseEmitter> events(
            @PathVariable String id,
            @RequestParam(defaultValue = "0") int after,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            HttpServletRequest http) {
        support.requireEnabled();
        long sid = sessionId(id);
        support.openTranscript(http, sid);
        SessionPrincipal me = Auth.admin(http);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        AtomicReference<ChatStreamSubscription> subscription = new AtomicReference<>();
        Runnable release = () -> Optional.ofNullable(subscription.get()).ifPresent(ChatStreamSubscription::close);
        emitter.onCompletion(release);
        emitter.onError(e -> release.run());
        emitter.onTimeout(() -> {
            release.run();
            emitter.complete();
        });
        subscription.set(agents.stream(
                sid,
                me.accountId(),
                Math.max(after, seq(lastEventId)),
                new ChatDeskStream(
                        emitter, json, support.names(), v -> support.dto(v, me), support.stillAllowed(http))));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                // 反向代理不要攒着不发
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    // ---------------------------------------------------------------- 接待

    @Operation(operationId = "chatAccept", summary = "接起排队中的会话（须在线且未满）")
    @PostMapping("/sessions/{id}/accept")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskSession accept(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        support.requireEnabled();
        long sid = sessionId(id);
        long me = Auth.admin(http).accountId();
        return support.write(http, "chat:session-accept", sid, idempotencyKey, Map.of(), () -> agents.accept(sid, me));
    }

    @Operation(operationId = "chatTakeOver", summary = "接管会话（须在线或暂离，不受接待上限约束；已关闭而仍可继续的会重开）")
    @PostMapping("/sessions/{id}/takeover")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskSession takeOver(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        support.requireEnabled();
        long sid = sessionId(id);
        long me = Auth.admin(http).accountId();
        return support.write(
                http, "chat:session-takeover", sid, idempotencyKey, Map.of(), () -> agents.takeOver(sid, me));
    }

    /** clientMessageId 即幂等键；不用入口幂等（会把正文明文存进幂等记录）。 */
    @Operation(operationId = "chatSend", summary = "发消息（只能是自己正在接待的会话，带上预览过的译文则原样用）；同一 clientMessageId 重放回同一条")
    @PostMapping("/sessions/{id}/messages")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskMessage send(@PathVariable String id, @RequestBody ChatDeskSendRequest req, HttpServletRequest http) {
        support.requireEnabled();
        return support.names()
                .message(agents.send(
                        sessionId(id),
                        Auth.admin(http).accountId(),
                        req.clientMessageId(),
                        req.text(),
                        req.translation()));
    }

    @Operation(operationId = "chatEnd", summary = "结束自己接待的会话")
    @PostMapping("/sessions/{id}/end")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskSession end(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long sid = sessionId(id);
        long me = Auth.admin(http).accountId();
        return support.write(http, "chat:session-end", sid, idempotencyKey, Map.of(), () -> agents.end(sid, me));
    }

    @Operation(operationId = "chatTransfer", summary = "转交给另一名在线且未满的坐席")
    @PostMapping("/sessions/{id}/transfer")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskSession transfer(
            @PathVariable String id,
            @Valid @RequestBody ChatDeskTransferRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        support.requireEnabled();
        long sid = sessionId(id);
        long me = Auth.admin(http).accountId();
        long to = agentId(req.agentId());
        return support.write(
                http,
                "chat:session-transfer",
                sid,
                idempotencyKey,
                Map.of("to", Long.toString(to)),
                () -> agents.transfer(sid, me, to));
    }

    @Operation(operationId = "chatClearFollowup", summary = "清除待跟进")
    @PostMapping("/sessions/{id}/followup/clear")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatDeskSession clearFollowup(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long sid = sessionId(id);
        long me = Auth.admin(http).accountId();
        return support.write(
                http, "chat:followup-clear", sid, idempotencyKey, Map.of(), () -> agents.clearFollowup(sid, me));
    }

    // ----------------------------------------------------------------

    private ChatDeskContact contact(ChatAgentSessionView v) {
        ChatContactDirectory directory = contacts.getIfAvailable();
        if (directory == null || v.contactId() == null) {
            return null;
        }
        return directory
                .find(v.contactId())
                .map(c -> new ChatDeskContact(
                        c.displayName() == null ? null : PiiMasker.maskName(c.displayName()),
                        c.email() == null ? null : PiiMasker.maskEmail(c.email()),
                        c.verified()))
                .orElse(null);
    }

    /** 当前商品在前，其余按选品清单顺序；目录里找不到的只给链接名。 */
    private List<ChatDeskListing> listings(ChatAgentSessionView v) {
        Set<String> slugs = new LinkedHashSet<>();
        if (v.listingSlug() != null) {
            slugs.add(v.listingSlug());
        }
        slugs.addAll(v.listSlugs());
        Map<String, B2bListingView> found = new HashMap<>();
        for (int page = 1; page <= LISTING_PAGES && found.size() < slugs.size(); page++) {
            PageResult<B2bListingView> p =
                    listings.search(new B2bListingQuery(null, null, null), new PageQuery(page, PageQuery.MAX_SIZE));
            p.items().stream().filter(l -> slugs.contains(l.slug())).forEach(l -> found.put(l.slug(), l));
            if ((long) page * PageQuery.MAX_SIZE >= p.total()) {
                break;
            }
        }
        List<ChatDeskListing> out = new ArrayList<>();
        for (String slug : slugs) {
            B2bListingView l = found.get(slug);
            out.add(
                    l == null
                            ? new ChatDeskListing(slug, null, null, null)
                            : new ChatDeskListing(
                                    slug,
                                    l.refNo(),
                                    l.content().title().zh(),
                                    l.content().title().en()));
        }
        return out;
    }

    private static long agentId(String id) {
        try {
            return Long.parseLong(id.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    /** EventSource 自动重连带的序号；不是数字按没有。 */
    private static int seq(String lastEventId) {
        return lastEventId == null || !lastEventId.matches("\\d{1,9}") ? 0 : Integer.parseInt(lastEventId);
    }
}
