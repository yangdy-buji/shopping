package com.yuanyuan.plugin.messagingses;

import com.sun.net.httpserver.HttpServer;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/**
 * 测试用的「SNS」：运行时用 keytool 生成自签证书（不在仓库里放私钥），本机 HTTP 服务提供证书与订阅确认地址，并按 SNS 规则给消息签名。
 * 生产只信 https 的 sns.*.amazonaws.com，测试经连接参数 {@code cert-host-pattern} / {@code allow-http-cert} 指到这里。
 */
final class FakeSns implements AutoCloseable {

    static final String TOPIC = "arn:aws:sns:us-east-1:000000000000:shop-ses-feedback";

    final PrivateKey key;
    final PrivateKey otherKey;
    final HttpServer server;
    final AtomicInteger confirmations = new AtomicInteger();
    final AtomicInteger certificateFetches = new AtomicInteger();
    private final JsonMapper json = JsonMapper.builder().build();

    FakeSns(Path dir) throws Exception {
        Path ks = dir.resolve("sns.p12");
        Process p = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "keytool")
                                .toString(),
                        "-genkeypair",
                        "-alias",
                        "sns",
                        "-keyalg",
                        "RSA",
                        "-keysize",
                        "2048",
                        "-validity",
                        "2",
                        "-dname",
                        "CN=sns.test",
                        "-storetype",
                        "PKCS12",
                        "-keystore",
                        ks.toString(),
                        "-storepass",
                        "changeit",
                        "-keypass",
                        "changeit")
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + out);
        }
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(ks.toFile())) {
            store.load(in, "changeit".toCharArray());
        }
        key = (PrivateKey) store.getKey("sns", "changeit".toCharArray());
        X509Certificate cert = (X509Certificate) store.getCertificate("sns");
        byte[] pem = ("-----BEGIN CERTIFICATE-----\n"
                        + Base64.getMimeEncoder().encodeToString(cert.getEncoded())
                        + "\n-----END CERTIFICATE-----\n")
                .getBytes(StandardCharsets.US_ASCII);
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair other = g.generateKeyPair();
        otherKey = other.getPrivate();
        Files.deleteIfExists(ks);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/SimpleNotificationService-test.pem", ex -> {
            certificateFetches.incrementAndGet();
            ex.sendResponseHeaders(200, pem.length);
            ex.getResponseBody().write(pem);
            ex.close();
        });
        server.createContext("/confirm", ex -> {
            confirmations.incrementAndGet();
            byte[] ok = "<ConfirmSubscriptionResponse/>".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });
        server.start();
    }

    String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    Map<String, String> settings() {
        return Map.of("topic-arn", TOPIC, "cert-host-pattern", "127\\.0\\.0\\.1", "allow-http-cert", "true");
    }

    static String bounce(String address, String bounceType) {
        return """
                {"eventType":"Bounce","bounce":{"bounceType":"%s","bounceSubType":"General",\
                "bouncedRecipients":[{"emailAddress":"%s","action":"failed","status":"5.1.1"}]},\
                "mail":{"messageId":"0100018c-ses-1","source":"system@vsgoods.com","destination":["%s"]}}""".formatted(bounceType, address, address);
    }

    static String complaint(String address) {
        return """
                {"notificationType":"Complaint","complaint":{"complainedRecipients":[{"emailAddress":"%s"}],\
                "complaintFeedbackType":"abuse"},"mail":{"messageId":"0100018c-ses-2"}}""".formatted(address);
    }

    /** 签好名的 Notification（SignatureVersion 2，SHA256withRSA）。 */
    byte[] notification(String messageId, String sesEvent, PrivateKey signer, boolean withSignature) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "Notification");
        m.put("MessageId", messageId);
        m.put("TopicArn", TOPIC);
        m.put("Message", sesEvent);
        m.put("Timestamp", "2026-12-24T12:00:00.000Z");
        m.put("SignatureVersion", "2");
        String toSign = "Message\n" + sesEvent + "\nMessageId\n" + messageId
                + "\nTimestamp\n2026-12-24T12:00:00.000Z\nTopicArn\n" + TOPIC + "\nType\nNotification\n";
        m.put("Signature", withSignature ? sign(signer, toSign) : "");
        m.put("SigningCertURL", base() + "/SimpleNotificationService-test.pem");
        return json.writeValueAsBytes(m);
    }

    byte[] subscriptionConfirmation(String messageId) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "SubscriptionConfirmation");
        m.put("MessageId", messageId);
        m.put("Token", "tok-1");
        m.put("TopicArn", TOPIC);
        m.put("Message", "You have chosen to subscribe to the topic");
        m.put("SubscribeURL", base() + "/confirm?Token=tok-1");
        m.put("Timestamp", "2026-12-24T12:00:00.000Z");
        m.put("SignatureVersion", "1");
        String toSign = "Message\n" + m.get("Message") + "\nMessageId\n" + messageId + "\nSubscribeURL\n"
                + m.get("SubscribeURL") + "\nTimestamp\n2026-12-24T12:00:00.000Z\nToken\ntok-1\nTopicArn\n" + TOPIC
                + "\nType\nSubscriptionConfirmation\n";
        Signature s = Signature.getInstance("SHA1withRSA");
        s.initSign(key);
        s.update(toSign.getBytes(StandardCharsets.UTF_8));
        m.put("Signature", Base64.getEncoder().encodeToString(s.sign()));
        m.put("SigningCertURL", base() + "/SimpleNotificationService-test.pem");
        return json.writeValueAsBytes(m);
    }

    private static String sign(PrivateKey k, String text) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(k);
        s.update(text.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
