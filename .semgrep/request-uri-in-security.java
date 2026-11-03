// 规则 request-uri-in-security-decision 的反例 / 正例 fixture（semgrep --test .semgrep/）。不参与编译，CI 主扫描排除本目录。
package fixture.semgrep;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class RequestUriFixture {

    private static final Logger log = LoggerFactory.getLogger(RequestUriFixture.class);

    boolean adminArea(HttpServletRequest request) {
        // ruleid: request-uri-in-security-decision
        return request.getRequestURI().startsWith("/api/admin");
    }

    boolean csrfExempt(HttpServletRequest req) {
        // ruleid: request-uri-in-security-decision
        String path = req.getRequestURI();
        return path.equals("/webhooks/support/sidebar");
    }

    String cookieFor(HttpServletRequest request) {
        // ruleid: request-uri-in-security-decision
        return request.getRequestURI().contains("/admin/") ? "SHOP_ADMIN_SID" : "SHOP_SID";
    }

    void audit(HttpServletRequest request, int status) {
        // ok: request-uri-in-security-decision
        log.info("open call {} {} -> {}", request.getMethod(), request.getRequestURI(), status);
        // ok: request-uri-in-security-decision
        log.warn("denied {}", request.getRequestURI());
    }

    boolean normalized(HttpServletRequest request) {
        // ok: request-uri-in-security-decision
        return RequestPaths.of(request).startsWith("/api/admin");
    }

    static final class RequestPaths {
        static String of(HttpServletRequest request) {
            return request.getServletPath();
        }
    }
}
