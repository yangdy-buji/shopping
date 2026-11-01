package com.yuanyuan.web.buyer.auth;

/**
 * 一个 OIDC 身份提供方的配置（Google、Apple）。端点默认取各家公开值，测试中指向模拟身份提供方。
 *
 * @param appleTeamId 仅 Apple：client_secret 为用 .p8 私钥签名的 ES256 JWT
 * @param formPost Apple 用 response_mode=form_post，回调为 POST
 */
public record OidcProvider(
        String id,
        String clientId,
        String clientSecret,
        String issuer,
        String authorizationEndpoint,
        String tokenEndpoint,
        String jwksUri,
        String scope,
        boolean formPost,
        String appleTeamId,
        String appleKeyId,
        String applePrivateKeyPem) {

    public boolean enabled() {
        return clientId != null && !clientId.isBlank();
    }
}
