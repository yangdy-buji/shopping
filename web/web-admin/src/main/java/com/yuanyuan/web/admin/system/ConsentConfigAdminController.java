package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * “内容与通知 / 同意层”（CMP 配置，管理后台 #15，变更 iteration-5 #531；权限 privacy:handle）：横幅开关与文案，存 sys_config，买家站经 /site/settings 读取。
 * 文案一改就把 site.consent.text-version 升一版（同一事务）：同意记录的 text_version 是证据，文案变了版本不变，证据就对不上。
 * 关闭横幅不等于默认同意：未决定的访客仍按未同意处理，只是不再询问。
 */
@Tag(name = "admin-consent-config")
@RestController
@RequestMapping("/api/admin/v1/privacy/consent-config")
@RequirePermission(Permissions.PRIVACY_HANDLE)
class ConsentConfigAdminController {

    static final String ENABLED = "site.consent.banner-enabled";
    static final String TITLE = "site.consent.title";
    static final String BODY = "site.consent.body";
    static final String VERSION = "site.consent.text-version";
    private static final int TITLE_MAX = 200;
    private static final int BODY_MAX = 1500;
    private static final Pattern TRAILING_NUMBER = Pattern.compile("^(.*?)(\\d+)$");

    private final ConfigAdminApi configs;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ConsentConfigAdminController(ConfigAdminApi configs, AuditApi audit, TransactionTemplate tx) {
        this.configs = configs;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * @param title 空 = 用买家站内置文案
     * @param version 乐观锁（文案版本行的 version）
     */
    record ConsentConfigView(boolean bannerEnabled, String title, String body, String textVersion, int version) {}

    record ConsentConfigUpdate(Boolean bannerEnabled, String title, String body, Integer version, String reason) {}

    private Map<String, ConfigAdminApi.SysConfigView> current() {
        return configs.listConfigs().stream()
                .filter(c -> c.key().startsWith("site.consent."))
                .collect(Collectors.toMap(ConfigAdminApi.SysConfigView::key, c -> c));
    }

    private ConsentConfigView view() {
        Map<String, ConfigAdminApi.SysConfigView> c = current();
        return new ConsentConfigView(
                !"false".equalsIgnoreCase(c.get(ENABLED).value()),
                c.get(TITLE).value(),
                c.get(BODY).value(),
                c.get(VERSION).value(),
                c.get(VERSION).version());
    }

    @Operation(operationId = "consentGetConfig", summary = "同意层配置")
    @GetMapping
    ConsentConfigView get() {
        return view();
    }

    @Operation(operationId = "consentUpdateConfig", summary = "修改同意层（文案变化自动升文案版本，已决定的访客会被重新询问；记审计）")
    @PutMapping
    ConsentConfigView update(@RequestBody ConsentConfigUpdate r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String title = clean(r.title(), TITLE_MAX);
        String body = clean(r.body(), BODY_MAX);
        tx.executeWithoutResult(s -> {
            Map<String, ConfigAdminApi.SysConfigView> c = current();
            int expected = r.version() == null ? -1 : r.version();
            boolean textChanged = !title.equals(nullToEmpty(c.get(TITLE).value()))
                    || !body.equals(nullToEmpty(c.get(BODY).value()));
            String enabled = String.valueOf(!Boolean.FALSE.equals(r.bannerEnabled()));
            Map<String, Object> detail = new LinkedHashMap<>();
            if (!enabled.equalsIgnoreCase(c.get(ENABLED).value())) {
                configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(
                        ENABLED, enabled, c.get(ENABLED).version(), op));
                detail.put("bannerEnabled", enabled);
            }
            if (textChanged) {
                configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(
                        TITLE, title, c.get(TITLE).version(), op));
                configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(
                        BODY, body, c.get(BODY).version(), op));
                String next = nextVersion(c.get(VERSION).value());
                // expected 不等于当前版本 = 别人刚改过文案：CONFIG_VERSION_CONFLICT，整个事务回滚
                configs.updateConfig(new ConfigAdminApi.UpdateConfigCommand(VERSION, next, expected, op));
                detail.put("textVersion", next);
            }
            if (!detail.isEmpty()) {
                audit.record(new AuditApi.AuditRecordCommand(
                        null,
                        "ADMIN",
                        op,
                        MerchantApi.SELF_SELLER_ID,
                        "privacy:consent-config:update",
                        "SYS_CONFIG",
                        "site.consent",
                        detail,
                        r.reason() == null || r.reason().isBlank()
                                ? null
                                : r.reason().strip(),
                        http.getRemoteAddr()));
            }
        });
        return view();
    }

    static String nextVersion(String current) {
        Matcher m = TRAILING_NUMBER.matcher(current == null ? "" : current);
        return m.matches() ? m.group(1) + (Long.parseLong(m.group(2)) + 1) : "cookie-v2";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 买家站按纯文本显示；含尖括号的一律拒绝，免得运营以为 HTML 会生效。 */
    private static String clean(String s, int max) {
        String v = s == null ? "" : s.strip();
        if (v.length() > max || v.indexOf('<') >= 0 || v.indexOf('>') >= 0) {
            throw new BizException(
                    ConfigError.CONFIG_VALUE_INVALID, MessageText.variant(ConfigError.CONFIG_VALUE_INVALID, "consent"));
        }
        return v;
    }
}
