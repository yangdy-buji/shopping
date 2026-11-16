package com.yuanyuan.user.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Passport（员工统一身份与权限）接入配置（变更 5-#785）。{@code staff-mode=PASSPORT} 时 issuer 必填。
 *
 * <p>放在 user 模块 api：web-admin（OIDC 登录）与 user（服务端调用 Passport 的目录登记、成员查询、导入）共读这一份，
 * user 不能依赖接口模块。{@link #toString()} 不输出 client_secret。
 *
 * @param issuer OIDC 发行方地址
 * @param clientId 本应用在 Passport 的 client_id
 * @param clientSecret client_secret（走 Secrets Manager，不入库、不进日志）
 * @param redirectUri 登录回调：{@code https://admin.{base}/api/admin/v1/auth/passport/callback}
 * @param postLogoutRedirectUri 退出后回跳地址
 * @param consoleUrl Passport 控制台地址（后台里的“账号与权限”跳转）
 * @param catalogSync 启动时是否把本应用的权限目录同步到 Passport，默认关闭（PASSPORT 模式下总是同步）
 * @param appKey 本应用在 Passport 的应用键，默认 {@code shopping}
 */
@ConfigurationProperties("shop.passport")
public record PassportProperties(
        String issuer,
        String clientId,
        String clientSecret,
        String redirectUri,
        String postLogoutRedirectUri,
        String consoleUrl,
        boolean catalogSync,
        @DefaultValue("shopping") String appKey) {

    @Override
    public String toString() {
        return "PassportProperties[issuer=" + issuer
                + ", clientId=" + clientId
                + ", clientSecret=" + (clientSecret == null || clientSecret.isEmpty() ? "" : "***")
                + ", redirectUri=" + redirectUri
                + ", postLogoutRedirectUri=" + postLogoutRedirectUri
                + ", consoleUrl=" + consoleUrl
                + ", catalogSync=" + catalogSync
                + ", appKey=" + appKey
                + "]";
    }
}
