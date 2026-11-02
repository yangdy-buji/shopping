package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.cs.api.CsSidebarApi;
import com.yuanyuan.cs.api.CsSidebarApi.SidebarContextView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.web.admin.cs.CsAdminDtos.CsSidebar;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部客服工具侧栏（设计 §3.1 时序“侧栏请求 → 验签 → 只读聚合 → 脱敏后的侧栏数据”；变更 iteration-3 #19、#134）：
 * 不走员工会话（@PublicEndpoint），由 cs 转 channel-open 按共享密钥 HMAC + 时间窗验签（失败 401 CS_SIDEBAR_SIGNATURE_INVALID）；
 * 该路径在 CsrfFilter 中精确豁免（无 Cookie 会话，CSRF 不适用）。返回与工作台同一份脱敏侧栏，绝不返回明文；
 * 每次访问记审计（accountType = SYSTEM，detail 只有 provider 与工单号）。
 */
@Tag(name = "admin-cs-tool")
@RestController
class ToolSidebarController {

    private final CsSidebarApi sidebar;
    private final CsSidebarAssembler assembler;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ToolSidebarController(CsSidebarApi sidebar, CsSidebarAssembler assembler, AuditApi audit, TransactionTemplate tx) {
        this.sidebar = sidebar;
        this.assembler = assembler;
        this.audit = audit;
        this.tx = tx;
    }

    @Operation(summary = "外部客服工具侧栏（签名请求；body：ticket_id、customer_email、buyer_token、order_no）")
    @PublicEndpoint
    @PostMapping("/api/admin/v1/cs/tool-sidebar/{provider}")
    CsSidebar sidebar(
            @PathVariable String provider, @RequestBody(required = false) byte[] body, HttpServletRequest request) {
        SidebarContextView ctx = sidebar.lookupForTool(provider, headers(request), body == null ? new byte[0] : body);
        CsSidebar s = assembler.assemble(ctx);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("provider", provider.toUpperCase(Locale.ROOT));
        detail.put("orders", s.orders().size());
        String target = ctx.caseSummary() == null ? "-" : ctx.caseSummary().caseNo();
        tx.executeWithoutResult(st -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "SYSTEM",
                0,
                null,
                "cs:sidebar:tool-view",
                "CASE",
                target,
                detail,
                null,
                request.getRemoteAddr())));
        return s;
    }

    static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> h = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            h.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return h;
    }
}
