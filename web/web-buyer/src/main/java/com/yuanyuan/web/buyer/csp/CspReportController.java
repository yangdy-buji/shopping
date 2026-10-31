package com.yuanyuan.web.buyer.csp;

import com.yuanyuan.common.pii.PiiMasker;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * CSP 违规上报（买家端前端架构 §5，PCI DSS 4.0.1 脚本完整性监控）。浏览器以 application/csp-report 或
 * application/reports+json 发送；记录指标 csp_violation_total 并写日志（掩码后、截断），由告警规则监控。
 * 不鉴权、不走 CSRF（浏览器自动发送），按 IP 限流在 WAF / 网关层配置。
 */
@RestController
public class CspReportController {

    private static final Logger log = LoggerFactory.getLogger(CspReportController.class);
    static final int MAX_LOGGED_CHARS = 2000;

    private final MeterRegistry meters;

    public CspReportController(MeterRegistry meters) {
        this.meters = meters;
    }

    @PostMapping(
            path = "/api/buyer/v1/csp-reports",
            consumes = {"application/csp-report", "application/reports+json", "application/json"})
    public ResponseEntity<Void> report(@RequestBody(required = false) String body) {
        meters.counter("csp_violation_total").increment();
        if (body != null && !body.isBlank()) {
            String trimmed = body.length() > MAX_LOGGED_CHARS ? body.substring(0, MAX_LOGGED_CHARS) : body;
            log.warn("csp violation report: {}", PiiMasker.scrub(trimmed));
        }
        return ResponseEntity.noContent().build();
    }
}
