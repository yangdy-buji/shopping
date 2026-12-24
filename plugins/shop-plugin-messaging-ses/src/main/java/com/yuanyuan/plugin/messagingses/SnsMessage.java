package com.yuanyuan.plugin.messagingses;

import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * SNS 推到 HTTPS 订阅的一条消息（Notification / SubscriptionConfirmation / UnsubscribeConfirmation）与它的待签名串。
 * 字段顺序与取舍按 AWS 文档“Verifying the signatures of Amazon SNS messages”：Notification 签 Message、MessageId、Subject（有才签）、Timestamp、
 * TopicArn、Type；两种确认消息签 Message、MessageId、SubscribeURL、Timestamp、Token、TopicArn、Type。每项为“键\n值\n”。
 */
record SnsMessage(
        String type,
        String messageId,
        String topicArn,
        String subject,
        String message,
        String timestamp,
        String token,
        String subscribeUrl,
        String signatureVersion,
        String signature,
        String signingCertUrl) {

    static final String NOTIFICATION = "Notification";
    static final String SUBSCRIPTION_CONFIRMATION = "SubscriptionConfirmation";
    static final String UNSUBSCRIBE_CONFIRMATION = "UnsubscribeConfirmation";

    static SnsMessage of(JsonNode n) {
        return new SnsMessage(
                text(n, "Type"),
                text(n, "MessageId"),
                text(n, "TopicArn"),
                n.has("Subject") && !n.get("Subject").isNull() ? text(n, "Subject") : null,
                text(n, "Message"),
                text(n, "Timestamp"),
                text(n, "Token"),
                text(n, "SubscribeURL"),
                text(n, "SignatureVersion"),
                text(n, "Signature"),
                text(n, "SigningCertURL"));
    }

    String stringToSign() {
        StringBuilder b = new StringBuilder();
        if (NOTIFICATION.equals(type)) {
            add(b, "Message", message);
            add(b, "MessageId", messageId);
            if (subject != null) {
                add(b, "Subject", subject);
            }
            add(b, "Timestamp", timestamp);
            add(b, "TopicArn", topicArn);
            add(b, "Type", type);
        } else {
            for (List<String> kv : List.of(
                    List.of("Message", message),
                    List.of("MessageId", messageId),
                    List.of("SubscribeURL", subscribeUrl),
                    List.of("Timestamp", timestamp),
                    List.of("Token", token),
                    List.of("TopicArn", topicArn),
                    List.of("Type", type))) {
                add(b, kv.get(0), kv.get(1));
            }
        }
        return b.toString();
    }

    private static void add(StringBuilder b, String key, String value) {
        b.append(key).append('\n').append(value).append('\n');
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || !v.isValueNode() ? "" : v.asString();
    }
}
