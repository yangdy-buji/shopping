package com.yuanyuan.web.admin.chat;

import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceApi.Settings;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatBusinessHoursItem;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatSettingsItem;
import com.yuanyuan.web.admin.chat.ChatAdminDtos.ChatSettingsRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 聊天设置（页面「B2B → 聊天设置」，chat:manage）：接待时间与节假日只用于对外展示。等待秒数、接待上限等在系统参数 chat.*。 */
@Tag(name = "admin-chat")
@RestController
@RequestMapping("/api/admin/v1/chat/settings")
@RequirePermission(Permissions.CHAT_MANAGE)
class ChatSettingsAdminController {

    private final ChatPresenceApi presence;
    private final ChatAdminSupport support;

    ChatSettingsAdminController(ChatPresenceApi presence, ChatAdminSupport support) {
        this.presence = presence;
        this.support = support;
    }

    @Operation(operationId = "chatSettings", summary = "聊天设置（接待时间、节假日、版本）")
    @GetMapping
    ChatSettingsItem get() {
        Settings s = presence.settings();
        return new ChatSettingsItem(ChatBusinessHoursItem.of(s.hours()), s.version());
    }

    @Operation(operationId = "saveChatSettings", summary = "保存接待时间与节假日；hours 为空表示不展示")
    @PutMapping
    ChatSettingsItem save(
            @Valid @RequestBody ChatSettingsRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal me = Auth.admin(http);
        return support.idempotent(http, "chat:settings-save", idempotencyKey, req, ChatSettingsItem.class, () -> {
            int version = presence.saveBusinessHours(
                    req.hours() == null ? null : req.hours().toApi(), req.version(), me.accountId());
            support.recordDone(
                    http,
                    me,
                    "chat:settings-save",
                    "chat_setting",
                    "1",
                    Map.of("shown", req.hours() != null, "version", version));
            return new ChatSettingsItem(req.hours(), version);
        });
    }
}
