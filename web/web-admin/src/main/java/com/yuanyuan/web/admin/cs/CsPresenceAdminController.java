package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 坐席自己的在线状态（客服 §6，变更 iteration-5 #491）：工作台每分钟心跳，手动切换上线、离开、离线。只影响自动分派，不审计。 */
@Tag(name = "admin-cs-presence")
@RestController
@RequestMapping("/api/admin/v1/cs/presence")
@RequirePermission(Permissions.CS_CASE)
class CsPresenceAdminController {

    private final CsSettingsApi settings;

    CsPresenceAdminController(CsSettingsApi settings) {
        this.settings = settings;
    }

    record CsPresenceStatus(String status) {}

    record SetCsPresenceRequest(@NotBlank String status) {}

    @Operation(operationId = "csPresenceHeartbeat", summary = "坐席工作台心跳，返回当前状态")
    @PostMapping("/heartbeat")
    CsPresenceStatus heartbeat(HttpServletRequest http) {
        return new CsPresenceStatus(settings.heartbeat(Auth.admin(http).accountId()));
    }

    @Operation(operationId = "setCsPresence", summary = "切换在线状态（ONLINE / AWAY / OFFLINE）")
    @PutMapping
    CsPresenceStatus set(@jakarta.validation.Valid @RequestBody SetCsPresenceRequest r, HttpServletRequest http) {
        long me = Auth.admin(http).accountId();
        settings.setPresence(me, r.status());
        return new CsPresenceStatus(r.status());
    }
}
