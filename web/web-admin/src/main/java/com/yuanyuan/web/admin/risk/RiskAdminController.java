package com.yuanyuan.web.admin.risk;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskApi.BlockType;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户与风控（管理后台 #13，权限 risk:manage）：六类黑名单、频率阈值、判定记录。写操作在用户模块内与审计同一事务。
 * 黑名单值只以脱敏展示值返回；判定记录的 IP 掩码。
 */
@Tag(name = "admin-risk")
@RestController
@RequestMapping("/api/admin/v1/risk")
class RiskAdminController {

    private final RiskAdminApi risk;

    RiskAdminController(RiskAdminApi risk) {
        this.risk = risk;
    }

    /**
     * @param value 原值，格式按类型：ACCOUNT 买家 id；EMAIL_DOMAIN 域名；ADDRESS line1|line2|city|region|postalCode；
     *     DEVICE 设备标识；IP 地址；CARD 类型:指纹哈希
     */
    record RiskAddBlockRequest(
            @NotNull BlockType type,
            @NotBlank String value,
            @NotBlank String reason,
            Instant expiresAt,
            String requestId) {}

    record RiskRemoveBlockRequest(String reason) {}

    record RiskIdResponse(String id) {}

    record RiskBlockItem(
            String id,
            BlockType type,
            String valueDisplay,
            String reason,
            String source,
            Instant expiresAt,
            boolean expired,
            String createdBy,
            Instant createdAt) {}

    record RiskConfigItem(
            String key, Map<String, Object> value, boolean defaultValue, String updatedBy, Instant updatedAt) {}

    record RiskUpdateConfigRequest(@NotNull Map<String, Object> value) {}

    record RiskDecisionItem(
            String id,
            RiskScene scene,
            String actorType,
            String actorId,
            RiskVerdict verdict,
            List<String> reasons,
            int score,
            String ipMasked,
            String bizNo,
            Boolean challengePassed,
            Instant createdAt) {}

    @Operation(summary = "黑名单列表（生效中，含已到期未移除）")
    @RequirePermission(Permissions.RISK_MANAGE)
    @GetMapping("/blocks")
    PageResult<RiskBlockItem> blocks(
            @RequestParam(required = false) BlockType type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return risk.listBlocks(type, new PageQuery(page, size))
                .map(b -> new RiskBlockItem(
                        String.valueOf(b.id()),
                        b.type(),
                        b.valueDisplay(),
                        b.reason(),
                        b.source(),
                        b.expiresAt(),
                        b.expired(),
                        b.createdBy() == null ? null : String.valueOf(b.createdBy()),
                        b.createdAt()));
    }

    @Operation(summary = "加入黑名单（幂等：已在名单中返回原记录；幂等键 requestId 或请求头 Idempotency-Key）")
    @RequirePermission(Permissions.RISK_MANAGE)
    @PostMapping("/blocks")
    @ResponseStatus(HttpStatus.CREATED)
    RiskIdResponse addBlock(
            @Valid @RequestBody RiskAddBlockRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        String requestId = req.requestId() != null ? req.requestId() : idempotencyKey;
        Long id = risk.addBlock(new RiskAdminApi.AddBlockCommand(
                requestId,
                req.type(),
                req.value(),
                req.reason(),
                req.expiresAt(),
                Auth.admin(http).accountId()));
        return new RiskIdResponse(String.valueOf(id));
    }

    @Operation(summary = "移出黑名单")
    @RequirePermission(Permissions.RISK_MANAGE)
    @PostMapping("/blocks/{blockId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeBlock(
            @PathVariable String blockId,
            @RequestBody(required = false) RiskRemoveBlockRequest req,
            HttpServletRequest http) {
        risk.removeBlock(parse(blockId), Auth.admin(http).accountId(), req == null ? null : req.reason());
    }

    @Operation(summary = "风控阈值（含代码默认值）")
    @RequirePermission(Permissions.RISK_MANAGE)
    @GetMapping("/configs")
    List<RiskConfigItem> configs() {
        return risk.listConfigs().stream()
                .map(c -> new RiskConfigItem(
                        c.key(),
                        c.value(),
                        c.defaultValue(),
                        c.updatedBy() == null ? null : String.valueOf(c.updatedBy()),
                        c.updatedAt()))
                .toList();
    }

    @Operation(summary = "修改风控阈值（热生效，最长 30 秒）")
    @RequirePermission(Permissions.RISK_MANAGE)
    @PutMapping("/configs/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateConfig(
            @PathVariable String key, @Valid @RequestBody RiskUpdateConfigRequest req, HttpServletRequest http) {
        risk.updateConfig(key, req.value(), Auth.admin(http).accountId());
    }

    @Operation(summary = "判定记录（保留 90 天）")
    @RequirePermission(Permissions.RISK_MANAGE)
    @GetMapping("/decisions")
    PageResult<RiskDecisionItem> decisions(
            @RequestParam(required = false) RiskScene scene,
            @RequestParam(required = false) RiskVerdict verdict,
            @RequestParam(required = false) String actorId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return risk.listDecisions(
                        new RiskAdminApi.RiskDecisionQuery(scene, verdict, actorId, from, to),
                        new PageQuery(page, size))
                .map(d -> new RiskDecisionItem(
                        String.valueOf(d.id()),
                        d.scene(),
                        d.actorType(),
                        d.actorId(),
                        d.verdict(),
                        d.reasons(),
                        d.score(),
                        d.ipMasked(),
                        d.bizNo(),
                        d.challengePassed(),
                        d.createdAt()));
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
