package com.yuanyuan.plugin.paymentpaypal;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.zip.CRC32;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PayPal webhook 证书本地验签（webhook-verification = cert；迭代 5 切片 5E）。PayPal 的规则：
 *
 * <ol>
 *   <li>签名串 = transmission_id|transmission_time|webhook_id|crc32(原始请求体)（CRC32 十进制无符号）
 *   <li>签名 = PAYPAL-TRANSMISSION-SIG（base64），算法 PAYPAL-AUTH-ALGO（SHA256withRSA）
 *   <li>公钥取自 PAYPAL-CERT-URL 下载的证书：只接受 https 且主机在白名单内（防伪造证书与 SSRF），证书链须由受信 CA 签发且在有效期内，
 *       主题须属于 paypal.com
 * </ol>
 *
 * 默认模式 api 调 PayPal verify-webhook-signature 接口（见 PayPalPaymentProvider），不经本类；本类供不想每条 webhook 多一次 API 调用的部署使用。
 * 证书按 URL 缓存。
 */
class PayPalWebhookVerifier {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookVerifier.class);

    private final Set<String> allowedHosts;
    private final Set<TrustAnchor> anchors;
    private final Function<URI, byte[]> fetcher;
    private final String subjectSuffix;
    private final Map<String, X509Certificate> cache = new ConcurrentHashMap<>();

    /**
     * @param fetcher 下载证书（测试中替换）
     * @param extraTrustPem 额外信任锚 PEM（可空）
     * @param subjectSuffix 叶子证书主题 CN 须以此结尾（生产为 paypal.com）
     */
    PayPalWebhookVerifier(
            List<String> allowedHosts, String extraTrustPem, Function<URI, byte[]> fetcher, String subjectSuffix) {
        Set<String> hosts = new HashSet<>();
        for (String h : allowedHosts == null ? PayPalPaymentProvider.DEFAULT_CERT_HOSTS : allowedHosts) {
            if (h != null && !h.isBlank()) {
                hosts.add(h.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.allowedHosts = Set.copyOf(hosts);
        this.anchors = trustAnchors(extraTrustPem);
        this.fetcher = fetcher;
        this.subjectSuffix = subjectSuffix == null ? "paypal.com" : subjectSuffix;
    }

    /** 签名串（与 PayPal 文档一致）。 */
    static String signatureBase(String transmissionId, String time, String webhookId, byte[] body) {
        CRC32 crc = new CRC32();
        crc.update(body == null ? new byte[0] : body);
        return transmissionId + "|" + time + "|" + webhookId + "|" + crc.getValue();
    }

    /** @return true = 验签通过；任何一步不满足都返回 false（不抛异常，调用方统一拒绝） */
    boolean verify(Map<String, String> headers, byte[] body, String webhookId) {
        String id = headers.get("paypal-transmission-id");
        String time = headers.get("paypal-transmission-time");
        String sig = headers.get("paypal-transmission-sig");
        String certUrl = headers.get("paypal-cert-url");
        String algo = headers.get("paypal-auth-algo");
        if (id == null || time == null || sig == null || certUrl == null || webhookId == null || webhookId.isBlank()) {
            return false;
        }
        if (algo != null && !"SHA256withRSA".equalsIgnoreCase(algo)) {
            log.warn("paypal webhook rejected: unsupported auth algo {}", algo);
            return false;
        }
        X509Certificate cert = certificate(certUrl);
        if (cert == null) {
            return false;
        }
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(cert.getPublicKey());
            s.update(signatureBase(id, time, webhookId, body).getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(sig));
        } catch (Exception e) {
            log.warn("paypal webhook signature check failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private X509Certificate certificate(String certUrl) {
        URI uri;
        try {
            uri = URI.create(certUrl);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !allowedHosts.contains(host)) {
            log.warn("paypal webhook rejected: cert url host not allowed ({})", host);
            return null;
        }
        X509Certificate cached = cache.get(certUrl);
        if (cached != null && valid(cached)) {
            return cached;
        }
        try {
            byte[] pem = fetcher.apply(uri);
            List<X509Certificate> chain = parse(pem);
            if (chain.isEmpty() || !trusted(chain)) {
                log.warn("paypal webhook rejected: cert chain not trusted");
                return null;
            }
            X509Certificate leaf = chain.getFirst();
            if (!valid(leaf) || !subjectOk(leaf)) {
                log.warn("paypal webhook rejected: cert expired or subject mismatch");
                return null;
            }
            cache.put(certUrl, leaf);
            return leaf;
        } catch (Exception e) {
            log.warn("paypal webhook cert fetch failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean valid(X509Certificate c) {
        try {
            c.checkValidity();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean subjectOk(X509Certificate c) {
        String dn = c.getSubjectX500Principal().getName();
        for (String part : dn.split(",")) {
            String p = part.trim();
            if (p.regionMatches(true, 0, "CN=", 0, 3)) {
                String cn = p.substring(3).toLowerCase(Locale.ROOT);
                return cn.equals(subjectSuffix) || cn.endsWith("." + subjectSuffix);
            }
        }
        return false;
    }

    static List<X509Certificate> parse(byte[] pem) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return cf.generateCertificates(new ByteArrayInputStream(pem)).stream()
                .map(X509Certificate.class::cast)
                .toList();
    }

    /**
     * 证书链是否可信：从叶子证书起逐级校验到信任锚（PKIX）。链里第一张本身就是信任锚的证书视为链的终点，只校验它之前的部分；
     * 叶子本身就是信任锚（测试 / 自建 CA 把签名证书直接配成信任锚）时直通。
     * 原先只要链里任意一张证书是信任锚就整条放行，自签叶子后面拼一张公开的受信根证书即可通过（全局 review 2026-12-19 S-01）。
     */
    private boolean trusted(List<X509Certificate> chain) {
        try {
            int end = chain.size();
            for (int i = 0; i < chain.size(); i++) {
                if (isAnchor(chain.get(i))) {
                    end = i;
                    break;
                }
            }
            if (end == 0) {
                return true; // 叶子证书本身就是信任锚
            }
            // 没有信任锚在链里时，末尾的自签根证书不参与校验（由信任锚提供）
            if (end == chain.size()
                    && end > 1
                    && chain.getLast()
                            .getSubjectX500Principal()
                            .equals(chain.getLast().getIssuerX500Principal())) {
                end--;
            }
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            PKIXParameters params = new PKIXParameters(anchors);
            params.setRevocationEnabled(false);
            CertPathValidator.getInstance("PKIX").validate(cf.generateCertPath(chain.subList(0, end)), params);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isAnchor(X509Certificate c) {
        for (TrustAnchor a : anchors) {
            if (a.getTrustedCert().equals(c)) {
                return true;
            }
        }
        return false;
    }

    private static Set<TrustAnchor> trustAnchors(String extraPem) {
        Set<TrustAnchor> out = new HashSet<>();
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((KeyStore) null);
            for (var tm : tmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager x) {
                    for (X509Certificate c : x.getAcceptedIssuers()) {
                        out.add(new TrustAnchor(c, null));
                    }
                }
            }
            if (extraPem != null && !extraPem.isBlank()) {
                for (X509Certificate c : parse(extraPem.getBytes(StandardCharsets.US_ASCII))) {
                    out.add(new TrustAnchor(c, null));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("cannot load trust anchors for paypal webhook verification", e);
        }
        return out;
    }
}
