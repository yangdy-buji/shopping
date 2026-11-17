package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.domain.SourceClassifier;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 站点地址（部署变量推导，与 scripts/lib/deploy-common.sh 的 derive_domains 一致）：
 * {@code shop.buyer.base-url}（PUBLIC_BUYER_URL，短链目标白名单与首页）、{@code shop.analytics.go-base-url}（PUBLIC_GO_URL，对外短链前缀，
 * 未配置时用买家站 /go/）。本站主机集合用于判定站内跳转。
 */
@Component
class AnalyticsSettings {

    private final String buyerBaseUrl;
    private final String goBaseUrl;
    private final Set<String> siteHosts;

    AnalyticsSettings(
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            @Value("${shop.analytics.go-base-url:}") String goBaseUrl) {
        this.buyerBaseUrl = trimSlash(buyerBaseUrl);
        this.goBaseUrl = goBaseUrl == null || goBaseUrl.isBlank() ? this.buyerBaseUrl + "/go" : trimSlash(goBaseUrl);
        Set<String> hosts = new LinkedHashSet<>();
        addHost(hosts, this.buyerBaseUrl);
        addHost(hosts, this.goBaseUrl);
        this.siteHosts = Set.copyOf(hosts);
    }

    String buyerBaseUrl() {
        return buyerBaseUrl;
    }

    String homeUrl() {
        return buyerBaseUrl + "/";
    }

    String shortUrl(String code) {
        return goBaseUrl + "/" + code;
    }

    Set<String> siteHosts() {
        return siteHosts;
    }

    private static void addHost(Set<String> hosts, String url) {
        try {
            String h = SourceClassifier.host(URI.create(url).getHost());
            if (h != null) {
                hosts.add(h);
            }
        } catch (IllegalArgumentException ignored) {
            // 配置错误时不加入；目标白名单仍以买家站地址为准
        }
    }

    private static String trimSlash(String s) {
        String t = s == null ? "" : s.strip();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }
}
