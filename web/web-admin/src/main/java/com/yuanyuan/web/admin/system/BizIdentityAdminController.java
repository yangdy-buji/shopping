package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务身份只读列表（平台 SPI 计划 A2，变更 platform-spi #8）。R6 起权限改为专用的 spi:read（变更 platform-spi #275）；
 * 后台页面「平台配置 → 扩展与接入」用 {@code /api/admin/v1/spi/biz-identities}（带是否有配置）与新增、启停接口，这个接口保留给已有调用方。
 */
@Tag(name = "admin-system-biz-identity")
@RestController
@RequestMapping("/api/admin/v1/system")
@RequirePermission(Permissions.SPI_READ)
class BizIdentityAdminController {

    private final BizIdentityApi identities;

    BizIdentityAdminController(BizIdentityApi identities) {
        this.identities = identities;
    }

    /**
     * @param parentCode 根为空
     * @param status ACTIVE / DISABLED
     */
    record BizIdentityItem(String code, String name, String parentCode, String status, int version, Instant updatedAt) {
        static BizIdentityItem of(BizIdentityView v) {
            return new BizIdentityItem(v.code(), v.name(), v.parentCode(), v.status(), v.version(), v.updatedAt());
        }
    }

    @Operation(operationId = "systemListBizIdentities", summary = "业务身份列表（根在前；后台改动最迟 30 秒生效）")
    @GetMapping("/biz-identities")
    List<BizIdentityItem> list() {
        return identities.list().stream().map(BizIdentityItem::of).toList();
    }
}
