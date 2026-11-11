package com.yuanyuan.web.admin.risk;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.BuyerAdminApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家账号（管理后台 #13“用户与风控”：用户查询（脱敏显示）、封禁与解封；变更 iteration-5 #700–#709）。
 * 查询 user:read，封禁 / 解封 user:ban；邮箱只返回掩码，按邮箱只做精确匹配。封禁、解封与审计在用户模块同一事务，
 * 封禁提交后立即吊销该买家全部会话。DTO 以 Buyer 前缀命名。
 */
@Tag(name = "admin-buyer")
@RestController
@RequestMapping("/api/admin/v1/buyers")
class BuyerAdminController {

    private final BuyerAdminApi buyers;

    BuyerAdminController(BuyerAdminApi buyers) {
        this.buyers = buyers;
    }

    /** id 为字符串（雪花 id 超出 JavaScript 安全整数）。 */
    record BuyerItem(
            String userId,
            String maskedEmail,
            String nickname,
            String status,
            String accountStatus,
            String registerSource,
            Instant createdAt,
            Instant lastLoginAt,
            int version) {}

    record BuyerHistoryItem(String action, String reason, String operatorId, Instant createdAt) {}

    record BuyerDetail(BuyerItem buyer, List<BuyerHistoryItem> history) {}

    /** @param version 列表 / 详情里看到的版本，用于防止覆盖他人刚做的修改；可空 */
    record BuyerStatusRequest(String reason, Integer version, String requestId) {}

    /**
     * @param email 完整邮箱（精确匹配，大小写不敏感）；放在请求体而不是查询串，避免明文邮箱进入网关访问日志与链路属性
     * @param userId 买家 id（字符串）
     * @param status NORMAL / FROZEN / BANNED / CLOSED
     */
    record BuyerSearchRequest(String email, String userId, String status, Integer page, Integer size) {}

    @Operation(summary = "买家查询（邮箱精确匹配或买家 id，状态筛选；邮箱掩码）。条件在请求体，邮箱不进 URL")
    @RequirePermission(Permissions.USER_READ)
    @PostMapping("/search")
    PageResult<BuyerItem> search(@RequestBody(required = false) BuyerSearchRequest req) {
        BuyerSearchRequest r = req == null ? new BuyerSearchRequest(null, null, null, null, null) : req;
        return buyers.search(
                        new BuyerAdminApi.BuyerSearchQuery(
                                blankToNull(r.email()), optionalId(r.userId()), blankToNull(r.status())),
                        new PageQuery(r.page() == null ? 1 : r.page(), r.size() == null ? 20 : r.size()))
                .map(BuyerAdminController::item);
    }

    @Operation(summary = "买家详情（含账号相关的后台操作记录）")
    @RequirePermission(Permissions.USER_READ)
    @GetMapping("/{userId}")
    BuyerDetail detail(@PathVariable String userId) {
        BuyerAdminApi.BuyerAdminDetail d = buyers.get(id(userId));
        return new BuyerDetail(
                item(d.buyer()),
                d.history().stream()
                        .map(h -> new BuyerHistoryItem(
                                h.action(), h.reason(), String.valueOf(h.operatorId()), h.createdAt()))
                        .toList());
    }

    @Operation(summary = "封禁（原因必填；提交后该买家全部会话立即失效；已封禁时幂等）")
    @RequirePermission(Permissions.USER_BAN)
    @PostMapping("/{userId}/ban")
    BuyerItem ban(
            @PathVariable String userId,
            @RequestBody(required = false) BuyerStatusRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return item(buyers.ban(command(userId, req, idempotencyKey, http)));
    }

    @Operation(summary = "解封（原因必填；恢复为正常状态，买家需重新登录）")
    @RequirePermission(Permissions.USER_BAN)
    @PostMapping("/{userId}/unban")
    BuyerItem unban(
            @PathVariable String userId,
            @RequestBody(required = false) BuyerStatusRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return item(buyers.unban(command(userId, req, idempotencyKey, http)));
    }

    static BuyerAdminApi.BuyerStatusCommand command(
            String userId, BuyerStatusRequest req, String idempotencyKey, HttpServletRequest http) {
        String requestId = req != null && req.requestId() != null ? req.requestId() : idempotencyKey;
        return new BuyerAdminApi.BuyerStatusCommand(
                requestId,
                id(userId),
                req == null ? null : req.reason(),
                req == null ? null : req.version(),
                Auth.admin(http).accountId());
    }

    static BuyerItem item(BuyerAdminApi.BuyerAdminView v) {
        return new BuyerItem(
                String.valueOf(v.userId()),
                v.maskedEmail(),
                v.nickname(),
                v.status(),
                v.accountStatus(),
                v.registerSource(),
                v.createdAt(),
                v.lastLoginAt(),
                v.version());
    }

    /** 查询参数里的买家 id：非数字时没有匹配（400），避免把任意文本当作“未填”而列出全部。 */
    static Long optionalId(String raw) {
        String v = blankToNull(raw);
        if (v == null) {
            return null;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static long id(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
