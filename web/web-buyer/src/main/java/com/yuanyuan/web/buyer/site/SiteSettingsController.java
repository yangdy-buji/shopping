package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家站运行时设置（迭代 4 切片 4，设计变更 iteration-4 #80、#82）：同一镜像跑多个环境，开关与 GA4 衡量 ID 不能在前端构建时固化，
 * 由 buyer-web 服务端经内网读取（缓存 60 秒）。公开、可被 CDN 缓存：/api/buyer/v1/site/ 下的 GET 不下发 XSRF Cookie（见 CsrfFilter）。
 */
@Tag(name = "buyer-site")
@RestController
@RequestMapping("/api/buyer/v1/site")
@PublicEndpoint
class SiteSettingsController {

    /** 法律与政策页面草稿（Draft — pending legal review）开关，默认关闭（用户决定 #3）。 */
    static final String LEGAL_PAGES_FLAG = "site.legal-pages";
    /** GA4 衡量 ID；空 = 关闭（用户决定 #5）。 */
    static final String GA4_ID_CONFIG = "web.ga4.measurement-id";

    private static final Pattern GA4_ID = Pattern.compile("^G-[A-Z0-9]{4,20}$");
    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final FeatureFlags flags;
    private final SysConfig config;

    SiteSettingsController(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    /**
     * @param legalPages 法律与政策页面、页脚链接与 “Your Privacy Choices” 入口是否开放
     * @param ga4MeasurementId 格式不合法或未配置时为 null（不加载 gtag）
     */
    record SiteSettingsResponse(boolean legalPages, String ga4MeasurementId) {}

    @Operation(summary = "买家站运行时设置：法律页面开关与 GA4 衡量 ID（公开，CDN 60 秒）")
    @GetMapping("/settings")
    ResponseEntity<SiteSettingsResponse> settings() {
        String id = config.getString(GA4_ID_CONFIG, "").trim();
        SiteSettingsResponse body = new SiteSettingsResponse(
                flags.isOn(LEGAL_PAGES_FLAG, FlagContext.empty()),
                GA4_ID.matcher(id).matches() ? id : null);
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(body);
    }
}
