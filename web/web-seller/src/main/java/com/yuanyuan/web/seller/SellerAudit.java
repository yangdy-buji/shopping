package com.yuanyuan.web.seller;

import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.user.api.AuditApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 商家员工操作的审计；调用方要与业务写入放在同一事务。 */
@Component
class SellerAudit {

    private final AuditApi audit;

    SellerAudit(AuditApi audit) {
        this.audit = audit;
    }

    void record(
            HttpServletRequest http, String action, String targetType, String targetId, Map<String, Object> detail) {
        StaffSession s = SellerSessions.current(http);
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                SessionPrincipal.SELLER_STAFF,
                s.staffId(),
                s.sellerId(),
                action,
                targetType,
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
