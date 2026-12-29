package com.yuanyuan.web.seller;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffView;
import com.yuanyuan.merchant.api.SellerAccountApi.UpdateStaff;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 商家自己的员工（店长管理，变更 iteration-5 #1065）。 */
@Tag(name = "seller-staff")
@RestController
@RequestMapping("/api/seller/v1/staff")
@RequirePermission(SellerPermissions.STAFF)
class SellerStaffController {

    private final SellerAccountApi accounts;
    private final NotificationSendApi mails;
    private final SellerAudit audit;
    private final TransactionTemplate tx;
    private final String baseUrl;

    SellerStaffController(
            SellerAccountApi accounts,
            NotificationSendApi mails,
            SellerAudit audit,
            TransactionTemplate tx,
            @Value("${shop.seller.base-url:http://localhost:8003}") String baseUrl) {
        this.accounts = accounts;
        this.mails = mails;
        this.audit = audit;
        this.tx = tx;
        this.baseUrl = baseUrl;
    }

    /** @param status INVITED / ACTIVE / DISABLED */
    record SellerStaffJson(
            String staffId,
            String email,
            String name,
            SellerRole role,
            String status,
            Instant lastLoginAt,
            Instant createdAt,
            int version) {
        @Override
        public String toString() {
            return "SellerStaffJson[staffId=" + staffId + "]";
        }
    }

    record InviteStaffRequest(String email, String name, SellerRole role) {
        @Override
        public String toString() {
            return "InviteStaffRequest[role=" + role + "]";
        }
    }

    @Operation(operationId = "sellerStaffList", summary = "员工列表")
    @GetMapping
    List<SellerStaffJson> list(HttpServletRequest http) {
        return accounts.listStaff(SellerSessions.current(http).sellerId()).stream()
                .map(SellerStaffController::json)
                .toList();
    }

    @Operation(operationId = "sellerStaffInvite", summary = "邀请员工，发邀请邮件")
    @PostMapping
    SellerStaffJson invite(@RequestBody InviteStaffRequest req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        return json(tx.execute(st -> {
            StaffView v = accounts.inviteStaff(me.sellerId(), req.email(), req.name(), req.role());
            audit(http, "merchant:staff:invite", v);
            // 事务提交后才发
            mails.sendNow(
                    new SendNowCommand(
                            "seller-invite:" + v.staffId(),
                            "SELLER_INVITE",
                            "EMAIL",
                            "SELLER_STAFF",
                            v.staffId(),
                            v.email(),
                            Map.of("sellerName", me.sellerName(), "loginUrl", baseUrl)),
                    // 指定语言：员工 id 不是买家 id，不能拿去查语言偏好
                    new SendOptions(null, SiteContext.chinaSite() ? "zh-CN" : "en-US", null));
            return v;
        }));
    }

    @Operation(operationId = "sellerStaffUpdate", summary = "改姓名、角色、停用或恢复；停用立即失效")
    @PutMapping("/{staffId}")
    SellerStaffJson update(@PathVariable String staffId, @RequestBody UpdateStaff req, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long id = SellerArguments.id(staffId);
        return json(tx.execute(st -> {
            StaffView v = accounts.updateStaff(me.sellerId(), me.staffId(), id, req);
            audit(http, "merchant:staff:update", v);
            return v;
        }));
    }

    private void audit(HttpServletRequest http, String action, StaffView v) {
        audit.record(
                http,
                action,
                "SELLER_STAFF",
                String.valueOf(v.staffId()),
                Map.of("role", v.role().name(), "status", v.status()));
    }

    private static SellerStaffJson json(StaffView v) {
        return new SellerStaffJson(
                String.valueOf(v.staffId()),
                v.email(),
                v.name(),
                v.role(),
                v.status(),
                v.lastLoginAt(),
                v.createdAt(),
                v.version());
    }
}
