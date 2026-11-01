package com.yuanyuan.web.buyer.auth;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.yuanyuan.common.crypto.Hashes;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * OIDC 授权码 + PKCE（API 与鉴权规范 §7）：生成授权地址、用授权码换 id_token、校验 id_token
 * （签名按 JWKS、iss、aud、exp、nonce）。只把校验后的身份（subject、email、email_verified）交给用户模块。
 */
public class OidcClient {

    /** 授权请求的临时状态，存在会话中，回调时核对。 */
    public record Pending(String provider, String state, String nonce, String codeVerifier, String next)
            implements java.io.Serializable {}

    public record VerifiedIdentity(String provider, String subject, String email, boolean emailVerified) {}

    private final RestClient http;
    private final Clock clock;
    private final Map<String, JWKSource<SecurityContext>> jwks = new ConcurrentHashMap<>();

    public OidcClient(RestClient http, Clock clock) {
        this.http = http;
        this.clock = clock;
    }

    public Pending newPending(String provider, String next) {
        return new Pending(provider, Hashes.randomToken(), Hashes.randomToken(), Hashes.randomToken(48), next);
    }

    public String authorizationUrl(OidcProvider p, Pending pending, String redirectUri) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("response_type", "code");
        q.put("client_id", p.clientId());
        q.put("redirect_uri", redirectUri);
        q.put("scope", p.scope());
        q.put("state", pending.state());
        q.put("nonce", pending.nonce());
        q.put("code_challenge", s256(pending.codeVerifier()));
        q.put("code_challenge_method", "S256");
        if (p.formPost()) {
            q.put("response_mode", "form_post");
        } else {
            q.put("prompt", "select_account");
        }
        String query = q.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return p.authorizationEndpoint() + "?" + query;
    }

    public VerifiedIdentity exchangeAndVerify(OidcProvider p, Pending pending, String code, String redirectUri)
            throws Exception {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        form.add("client_id", p.clientId());
        form.add("client_secret", clientSecret(p));
        form.add("code_verifier", pending.codeVerifier());
        JsonNode token = http.post()
                .uri(p.tokenEndpoint())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class);
        String idToken = token == null ? null : token.path("id_token").asString(null);
        if (idToken == null) {
            throw new IllegalStateException("token response has no id_token");
        }
        JWTClaimsSet claims = verify(p, idToken);
        if (!pending.nonce().equals(claims.getStringClaim("nonce"))) {
            throw new IllegalStateException("nonce mismatch");
        }
        Object ev = claims.getClaim("email_verified");
        boolean emailVerified = Boolean.TRUE.equals(ev) || "true".equals(ev);
        return new VerifiedIdentity(p.id(), claims.getSubject(), claims.getStringClaim("email"), emailVerified);
    }

    JWTClaimsSet verify(OidcProvider p, String idToken) throws Exception {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        JWKSource<SecurityContext> source = jwks.computeIfAbsent(p.id(), k -> {
            try {
                return JWKSourceBuilder.create(URI.create(p.jwksUri()).toURL()).build();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        processor.setJWSKeySelector(
                new JWSVerificationKeySelector<>(Set.of(JWSAlgorithm.RS256, JWSAlgorithm.ES256), source));
        DefaultJWTClaimsVerifier<SecurityContext> verifier = new DefaultJWTClaimsVerifier<>(
                p.clientId(),
                new JWTClaimsSet.Builder().issuer(p.issuer()).build(),
                Set.of("sub", "iat", "exp", "nonce"));
        verifier.setMaxClockSkew(60);
        processor.setJWTClaimsSetVerifier(verifier);
        return processor.process(SignedJWT.parse(idToken), null);
    }

    /** Apple 的 client_secret：ES256 签名 JWT，有效期 5 分钟（每次换码现签）。 */
    String clientSecret(OidcProvider p) throws Exception {
        if (p.appleTeamId() == null || p.appleTeamId().isBlank()) {
            return p.clientSecret();
        }
        String pem = p.applePrivateKeyPem()
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        ECPrivateKey key = (ECPrivateKey) KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        Date now = Date.from(clock.instant());
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256)
                        .keyID(p.appleKeyId())
                        .type(JOSEObjectType.JWT)
                        .build(),
                new JWTClaimsSet.Builder()
                        .issuer(p.appleTeamId())
                        .issueTime(now)
                        .expirationTime(Date.from(clock.instant().plus(Duration.ofMinutes(5))))
                        .audience("https://appleid.apple.com")
                        .subject(p.clientId())
                        .build());
        jwt.sign(new ECDSASigner(key));
        return jwt.serialize();
    }

    static String s256(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
