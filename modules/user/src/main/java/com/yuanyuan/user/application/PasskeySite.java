package com.yuanyuan.user.application;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 通行密钥绑定的域名（cn-#152）。浏览器只在 https（或本机 localhost）且页面域名属于 rpId 时才肯用；配置不满足时按不可用处理并告警，
 * 登录页不显示、接口拒绝，不影响启动与其他登录方式（与支付宝登录一致）。rpId 上线后不能改：改了已开通的全部失效。
 */
@Component
class PasskeySite {

    private static final Logger log = LoggerFactory.getLogger(PasskeySite.class);

    private final String rpId;
    private final Set<String> origins;
    private final boolean usable;

    PasskeySite(
            LoginMethods methods,
            @Value("${shop.auth.passkey.rp-id:}") String rpId,
            @Value("${shop.auth.passkey.origins:}") List<String> origins) {
        this.rpId = rpId.strip().toLowerCase(Locale.ROOT);
        this.origins = new LinkedHashSet<>();
        for (String o : origins) {
            if (!o.isBlank()) {
                this.origins.add(o.strip().replaceAll("/+$", ""));
            }
        }
        // 裸域名直接出页面、不跳 www，同一站点两个地址都要能用
        if (!this.rpId.isEmpty() && !"localhost".equals(this.rpId) && !this.origins.isEmpty()) {
            this.origins.add("https://" + this.rpId);
        }
        boolean enabled = methods.isEnabled(LoginMethods.PASSKEY);
        this.usable = enabled
                && !this.rpId.isEmpty()
                && !this.origins.isEmpty()
                && this.origins.stream().allMatch(this::accepts);
        if (enabled && !usable) {
            log.warn(
                    "passkey sign-in is enabled but origins {} don't fit rp id '{}' (https required); the option is hidden",
                    this.origins,
                    this.rpId);
        }
    }

    private boolean accepts(String origin) {
        URI u;
        try {
            u = URI.create(origin);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String host = u.getHost();
        if (host == null || !(host.equals(rpId) || host.endsWith("." + rpId))) {
            return false;
        }
        return "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && "localhost".equals(host));
    }

    boolean usable() {
        return usable;
    }

    String rpId() {
        return rpId;
    }

    Set<String> origins() {
        return origins;
    }
}
