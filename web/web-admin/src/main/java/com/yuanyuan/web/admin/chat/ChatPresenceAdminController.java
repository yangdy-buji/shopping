package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceApi.Presence;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatMyPresence;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatPresenceItem;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatPresenceRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 坐席的在线状态（设计 22-B2B 贸易站 §6.2）：手动切换，后台页面每 30 秒心跳，90 秒没有按离线。不审计。 */
@Tag(name = "admin-chat")
@RestController
@RequestMapping("/api/admin/v1/chat")
class ChatPresenceAdminController {

    private final ChatPresenceApi presence;
    private final ChatAdminSupport support;

    ChatPresenceAdminController(ChatPresenceApi presence, ChatAdminSupport support) {
        this.presence = presence;
        this.support = support;
    }

    @Operation(operationId = "chatPresenceHeartbeat", summary = "坐席心跳（不改状态），返回自己的状态与接待数")
    @PostMapping("/presence/heartbeat")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatMyPresence heartbeat(HttpServletRequest http) {
        return mine(presence.heartbeat(Auth.admin(http).accountId()));
    }

    @Operation(operationId = "setChatPresence", summary = "切换在线状态（ONLINE / AWAY / OFFLINE）")
    @PutMapping("/presence")
    @RequirePermission(Permissions.CHAT_AGENT)
    ChatMyPresence set(@Valid @RequestBody ChatPresenceRequest req, HttpServletRequest http) {
        if (req.status() != ChatPresenceStatus.OFFLINE) {
            support.requireEnabled();
        }
        return mine(presence.setStatus(Auth.admin(http).accountId(), req.status()));
    }

    @Operation(operationId = "chatPresenceLeave", summary = "后台页面关闭：约 35 秒后按离线；期间有心跳（刷新、别的标签页）即恢复")
    @PostMapping("/presence/leave")
    @RequirePermission(Permissions.CHAT_AGENT)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void leave(HttpServletRequest http) {
        presence.leave(Auth.admin(http).accountId());
    }

    @Operation(operationId = "chatAgents", summary = "此刻在线或暂离的坐席（转交用）")
    @GetMapping("/agents")
    @RequirePermission({Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE})
    List<ChatPresenceItem> agents() {
        ChatAdminSupport.Names names = support.names();
        return presence.active().stream()
                .map(p -> ChatPresenceItem.of(p, names.of(p.agentId())))
                .toList();
    }

    private ChatMyPresence mine(Presence p) {
        return new ChatMyPresence(support.enabled(), p.status(), p.serving(), p.capacity());
    }
}
