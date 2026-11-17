package com.yuanyuan.web.buyer.analytics;

import com.yuanyuan.analytics.api.ShortLinkApi;
import com.yuanyuan.analytics.api.ShortLinkApi.ShortLinkTarget;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短链跳转（引流页「来源归因」2；平台 SPI 计划 K1 步骤 9）：{@code GET /go/{code}}。网关 C1 把 {@code go.{基础域名}/{码}} 与旧端口的 {@code /go/}
 * 转发到这里（不转发 Cookie，设计变更 platform-spi #110）。302 到目标地址（已拼 UTM 与 utm_id）；码不存在或已停用 302 到首页、不计点击。
 * 不建会话、不写 Cookie（显式 getSession(false)）；点击异步计数，失败不影响跳转。HEAD 只跳转不计数（链接预览常用 HEAD 探测）。
 */
@Tag(name = "buyer-analytics")
@RestController
class ShortLinkController {

    private final ShortLinkApi links;
    private final Clock clock;

    ShortLinkController(ShortLinkApi links, Clock clock) {
        this.links = links;
        this.clock = clock;
    }

    @Operation(
            operationId = "analyticsShortLinkRedirect",
            summary = "短链跳转：302 到本站落地页（带 UTM 与 utm_id=sl_{code}）；不存在或已停用 302 到首页")
    @RequestMapping(
            value = "/go/{code}",
            method = {RequestMethod.GET, RequestMethod.HEAD})
    ResponseEntity<Void> go(@PathVariable String code, HttpServletRequest http) {
        http.getSession(false);
        Optional<ShortLinkTarget> target = links.resolve(code);
        if (target.isPresent() && "GET".equals(http.getMethod())) {
            links.recordClick(code, http.getHeader("User-Agent"), clock.instant());
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(target.map(ShortLinkTarget::targetUrl).orElseGet(links::homeUrl)))
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
