package com.yuanyuan.plugin.messagingsmtp;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.SendOutcome;
import com.yuanyuan.spi.tck.messaging.SmtpStubServer;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 线格式对比（平台 SPI 计划 M1，platform-spi #864）：总控决定 M1 不保留旧实现，没有旧实现可同时跑。迁移前在 {@code github/main} f6e7c69b 上用旧
 * {@code SmtpEmailProvider} + Spring {@code JavaMailSenderImpl}（与 application.yml 同样的 JavaMail 属性）对录制 SMTP 发了同样两封邮件，存成
 * {@code src/test/resources/smtp/wire-golden.txt}。这里让包用真实 JavaMail 对 TCK 的脚本化 SMTP 发同样两封，逐行比较：MAIL FROM、RCPT TO、
 * 全部邮件头（含 Subject 编码、List-Unsubscribe、List-Unsubscribe-Post、MIME-Version）、多部分结构（mixed → related → alternative）与各部分的
 * Content-Type / Content-Transfer-Encoding、正文编码。规范化：Date 值、multipart 边界（按出现顺序编号）、Message-ID 值（并断言它等于返回的 id）；
 * 两个 List-Unsubscribe 头的先后不比（迁移前后都按 {@code Map.copyOf} 的迭代顺序写，本来就不固定）。
 */
class SmtpWireParityTest {

    final SmtpStubServer smtp = new SmtpStubServer();

    @AfterEach
    void stop() {
        smtp.close();
    }

    CallContext ctx() {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("host", smtp.host());
        s.put("port", String.valueOf(smtp.port()));
        s.put("username", "");
        s.put("auth", "false");
        s.put("starttls", "false");
        s.put("connect-timeout-ms", "3000");
        s.put("read-timeout-ms", "5000");
        s.put("write-timeout-ms", "5000");
        s.put("from", "VS Mall <no-reply@yuanyuan.local>");
        s.put("marketing-from", "VS Mall Deals <deals@news.yuanyuan.local>");
        return TckCallContexts.of(Map.of(), s);
    }

    @Test
    void packageSendsTheSameSmtpAsTheRecordedPlatformClient() throws IOException {
        SmtpMessagingProvider provider = new SmtpMessagingProvider();
        SendOutcome promo = provider.email()
                .orElseThrow()
                .send(
                        ctx(),
                        new EmailMessage(
                                "Jane Buyer <jane.buyer@example.test>",
                                "Your cart misses you — 20% off",
                                "Hi Jane,\nCome back.\n",
                                "<p>Hi Jane,</p><p>Come back — 20% off.</p>",
                                Map.of(
                                        "List-Unsubscribe",
                                        "<https://www.vsmall.cc/u?token=abc>, <mailto:unsub@vsmall.cc>",
                                        "List-Unsubscribe-Post",
                                        "List-Unsubscribe=One-Click"),
                                true));
        SendOutcome otp = provider.email()
                .orElseThrow()
                .send(
                        ctx(),
                        new EmailMessage(
                                "buyer@example.test",
                                "Your code is 123456",
                                "Your verification code is 123456.\n",
                                null,
                                Map.of(),
                                false));
        assertThat(promo).isInstanceOf(SendOutcome.Accepted.class);
        assertThat(otp).isInstanceOf(SendOutcome.Accepted.class);
        List<String> ids = List.of(
                ((SendOutcome.Accepted) promo).providerMessageId(), ((SendOutcome.Accepted) otp).providerMessageId());

        List<String> transcript = smtp.transcript();
        // 发出的 Message-ID 就是返回给平台（写进发送日志）的 id
        assertThat(transcript).contains("D: Message-ID: " + ids.get(0), "D: Message-ID: " + ids.get(1));

        assertThat(normalize(transcript, ids)).containsExactlyElementsOf(normalize(golden(), List.of()));
    }

    static List<String> golden() throws IOException {
        try (InputStream in = SmtpWireParityTest.class.getResourceAsStream("/smtp/wire-golden.txt")) {
            assertThat(in).as("wire-golden.txt").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.startsWith("#"))
                    .toList();
        }
    }

    private static final Pattern BOUNDARY = Pattern.compile("boundary=\"(----=_Part_[0-9_.]+)\"");

    static List<String> normalize(List<String> lines, List<String> messageIds) {
        Map<String, String> boundaries = new LinkedHashMap<>();
        List<String> out = new ArrayList<>();
        for (String raw : lines) {
            String l = raw;
            Matcher m = BOUNDARY.matcher(l);
            if (m.find()) {
                boundaries.putIfAbsent(m.group(1), "<boundary-" + boundaries.size() + ">");
            }
            for (Map.Entry<String, String> b : boundaries.entrySet()) {
                l = l.replace(b.getKey(), b.getValue());
            }
            if (l.startsWith("D: Date: ")) {
                l = "D: Date: <date>";
            }
            for (String id : messageIds) {
                l = l.replace(id, "<message-id>");
            }
            out.add(l);
        }
        // 两个 List-Unsubscribe 头相邻、先后不固定：排成固定顺序再比
        for (int i = 0; i + 1 < out.size(); i++) {
            if (out.get(i).startsWith("D: List-Unsubscribe")
                    && out.get(i + 1).startsWith("D: List-Unsubscribe")
                    && out.get(i).compareTo(out.get(i + 1)) > 0) {
                String a = out.get(i);
                out.set(i, out.get(i + 1));
                out.set(i + 1, a);
            }
        }
        return out;
    }
}
