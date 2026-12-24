package com.yuanyuan.plugin.messagingresend;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/** 测试用：按 Svix 规则签名的 Resend 回调。 */
final class ResendWebhooks {

    static final byte[] KEY = "tck-resend-signing-key-0123456789".getBytes(StandardCharsets.UTF_8);
    static final String SECRET = "whsec_" + Base64.getEncoder().encodeToString(KEY);
    static final byte[] OTHER_KEY = "another-signing-key-9876543210xx".getBytes(StandardCharsets.UTF_8);

    private ResendWebhooks() {}

    static String bounced(String to, String bounceType) {
        return """
                {"type":"email.bounced","created_at":"2026-12-24T12:00:00.000Z","data":{"email_id":"em_123",\
                "from":"VS Goods <system@vsgoods.com>","to":["%s"],"subject":"Your code",\
                "bounce":{"message":"mailbox does not exist","subType":"General","type":"%s"}}}"""
                .formatted(to, bounceType);
    }

    static String complained(String to) {
        return """
                {"type":"email.complained","created_at":"2026-12-24T12:00:00.000Z","data":{"email_id":"em_456",\
                "from":"VS Goods <system@vsgoods.com>","to":["%s"],"subject":"Order shipped"}}"""
                .formatted(to);
    }

    static String delivered(String to) {
        return """
                {"type":"email.delivered","created_at":"2026-12-24T12:00:00.000Z","data":{"email_id":"em_789","to":["%s"]}}"""
                .formatted(to);
    }

    static Map<String, String> headers(byte[] key, String id, Instant at, String body) {
        String ts = Long.toString(at.getEpochSecond());
        return Map.of(
                "svix-id", id,
                "svix-timestamp", ts,
                "svix-signature", "v1," + SvixSignature.sign(key, id, ts, body.getBytes(StandardCharsets.UTF_8)));
    }
}
