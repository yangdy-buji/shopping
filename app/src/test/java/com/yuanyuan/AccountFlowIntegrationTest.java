package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 账号与权限切片的端到端集成测试（真实 HTTP + Cookie，MySQL + Redis 容器）：
 * CSRF、邮箱验证码一步注册登录、限流、地址簿、新设备提醒与“不是我”链接、员工登录与 TOTP 绑定、默认拒绝、停用即下线。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 邮件路由到本类注册的捕获供应商（消息渠道 SPI，变更 iteration-4 #220）
            "shop.messaging.routes.email=capture"
        })
@ActiveProfiles({"web", "test"})
class AccountFlowIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    /** 邮件渠道的捕获供应商（code = capture，经 shop.messaging.routes.email=capture 选中，替代 SMTP）：记录发出的邮件，测试从中读取验证码与链接。 */
    static class CapturingEmailSender implements ChannelProvider {
        final List<OutboundMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public MessageChannel channel() {
            return MessageChannel.EMAIL;
        }

        @Override
        public String code() {
            return "capture";
        }

        @Override
        public Capabilities capabilities() {
            return new Capabilities(true, true);
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            sent.add(message);
            return new SendReceipt(MessageChannel.EMAIL, "test", "<" + sent.size() + "@test>");
        }

        /** 发给 to、主题含 subjectPart 的最后一封，见 {@link AccountFlowIntegrationTest#lastMail}。 */
        OutboundMessage last(String to, String subjectPart) {
            return lastMail(sent, to, subjectPart);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmailSender mail;

    @Autowired
    JdbcClient jdbc;

    final JsonMapper json = JsonMapper.builder().build();

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf, String... headers)
                throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (withCsrf) {
                b.header("X-XSRF-TOKEN", xsrf());
            }
            for (int i = 0; i + 1 < headers.length; i += 2) {
                b.header(headers[i], headers[i + 1]);
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create(path.startsWith("http") ? path : "http://localhost:" + port + path);
        }
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    String loginBuyer(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = match(mail.last(email.toLowerCase(), "verification code").subject(), "(\\d{6})");
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    @Test
    void buyerRegistersByEmailCodeManagesAddressesAndRevokesUnknownDevice() throws Exception {
        Browser phone = new Browser();
        String email = "Ann.Flow@Example.test";

        // CSRF：没有请求头的写请求被拒
        phone.get("/api/buyer/v1/auth/providers");
        assertThat(phone.send("POST", "/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}", false)
                        .statusCode())
                .isEqualTo(403);

        HttpResponse<String> sent = phone.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        // 60 秒冷却
        HttpResponse<String> again = phone.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(again.statusCode()).isEqualTo(429);
        assertThat(body(again).get("code").asString()).isEqualTo("AUTH_OTP_COOLDOWN");

        String code =
                match(mail.last("ann.flow@example.test", "verification code").subject(), "(\\d{6})");
        HttpResponse<String> wrong = phone.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\""
                        + (code.equals("000000") ? "111111" : "000000") + "\"}");
        assertThat(wrong.statusCode()).as(wrong.body()).isEqualTo(422);
        assertThat(body(wrong).get("code").asString()).isEqualTo("AUTH_OTP_INVALID");
        HttpResponse<String> ok = phone.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code
                        + "\",\"marketingEmailOptIn\":false}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(body(ok).get("newlyRegistered").asBoolean()).isTrue();
        String userId = body(ok).get("userId").asString();
        assertThat(phone.cookies.getCookieStore().getCookies())
                .anyMatch(c -> c.getName().equals("SHOP_SID") && c.isHttpOnly());
        // 域名配置化（上线前收尾 E）：会话、设备与 XSRF Cookie 都是 host-only（不带 Domain），www 与 admin 等子域互不共享
        assertThat(ok.headers().allValues("Set-Cookie"))
                .isNotEmpty()
                .noneMatch(h -> h.toLowerCase(java.util.Locale.ROOT).contains("domain="));

        // 库中：邮箱小写、验证码只存哈希、三条同意记录、失败计次落库
        assertThat(jdbc.sql("SELECT email FROM `user` WHERE id = ?")
                        .param(Long.parseLong(userId))
                        .query(String.class)
                        .single())
                .isEqualTo("ann.flow@example.test");
        // 注册记录当前条款版本（sys_config site.legal.terms-version，review 跟进 D #204）
        assertThat(jdbc.sql("SELECT terms_version FROM `user` WHERE id = ?")
                        .param(Long.parseLong(userId))
                        .query(String.class)
                        .single())
                .isEqualTo("2026-12-20");
        assertThat(jdbc.sql("SELECT attempts FROM otp_challenge WHERE id = ?")
                        .param(Long.parseLong(challengeId))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT code_hash FROM otp_challenge WHERE id = ?")
                        .param(Long.parseLong(challengeId))
                        .query(String.class)
                        .single())
                .doesNotContain(code);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consent_record WHERE subject_id = ?")
                        .param(userId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);

        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // 地址：先校验再保存；第一个地址自动设为默认
        String addr =
                "{\"receiverName\":\"Ann\",\"phone\":\"+14155550101\",\"country\":\"US\",\"region\":\"ca\",\"city\":\"San Francisco\",\"line1\":\"417 Montgomery Street\",\"postalCode\":\"94104\"}";
        HttpResponse<String> verify = phone.post("/api/buyer/v1/addresses/verify", addr);
        assertThat(verify.statusCode()).as(verify.body()).isEqualTo(200);
        assertThat(body(verify).get("deliverable").asBoolean()).isTrue();
        assertThat(body(verify).get("suggested").get("line1").asString()).isEqualTo("417 MONTGOMERY ST");
        HttpResponse<String> saved = phone.post(
                "/api/buyer/v1/addresses", "{\"address\":" + body(verify).get("suggested") + ",\"verified\":true}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
        assertThat(body(saved).get("isDefault").asBoolean()).isTrue();
        HttpResponse<String> invalid = phone.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"\",\"phone\":\"x\",\"region\":\"California\",\"city\":\"SF\",\"line1\":\"1 A St\",\"postalCode\":\"9410\"}}");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(body(invalid).get("details").get("fields").has("postalCode")).isTrue();
        // ZIP 与州不一致（CA + 10001，zip3_region 推导为 NY）：字段错误，不保存（变更 iteration-5 #732，UAT E12）
        HttpResponse<String> mismatch = phone.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Ann\",\"phone\":\"+14155550101\",\"country\":\"US\",\"region\":\"CA\","
                        + "\"city\":\"New York\",\"line1\":\"1 Broadway\",\"postalCode\":\"10001\"}}");
        assertThat(mismatch.statusCode()).as(mismatch.body()).isEqualTo(400);
        assertThat(body(mismatch).get("details").get("fields").get("postalCode").asString())
                .contains("isn't in CA");
        assertThat(body(phone.get("/api/buyer/v1/addresses"))).hasSize(1);

        // 新设备登录：发提醒邮件；邮件里的“不是我”链接登出该设备
        Browser laptop = new Browser();
        loginBuyer(laptop, email);
        String alert = mail.last("ann.flow@example.test", "New sign-in").textBody();
        String token = match(alert, "/account/sessions/revoke\\?token=(\\S+)");
        assertThat(body(phone.get("/api/buyer/v1/auth/sessions"))).hasSize(2);
        // 邮件链接打开的是买家站确认页；页面 POST 令牌才登出（邮件网关的 GET 预取不会误登出）
        Browser mailClient = new Browser();
        HttpResponse<String> revoked =
                mailClient.post("/api/buyer/v1/auth/sessions/revoke", "{\"token\":\"" + token + "\"}");
        assertThat(revoked.statusCode()).as(revoked.body()).isEqualTo(200);
        assertThat(body(revoked).get("revoked").asBoolean()).isTrue();
        assertThat(body(mailClient.post("/api/buyer/v1/auth/sessions/revoke", "{\"token\":\"" + token + "\"}"))
                        .get("revoked")
                        .asBoolean())
                .isFalse();
        assertThat(laptop.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // 登出
        assertThat(phone.post("/api/buyer/v1/auth/logout", null).statusCode()).isEqualTo(204);
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(phone.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(401);
    }

    @Test
    void staffLoginRequiresTotpAndPermissionsAreEnforced() throws Exception {
        Browser admin = new Browser();
        JsonNode first = body(admin.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        assertThat(first.get("status").asString()).isEqualTo("MFA_ENROLL_REQUIRED");
        assertThat(first.get("otpauthUri").asString()).startsWith("otpauth://totp/");
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        assertThat(body(enrolled).get("session").get("permissions").toString()).contains("*");
        assertThat(admin.cookies.getCookieStore().getCookies())
                .anyMatch(c -> c.getName().equals("SHOP_ADMIN_SID"));
        assertThat(enrolled.headers().allValues("Set-Cookie"))
                .isNotEmpty()
                .noneMatch(h -> h.toLowerCase(java.util.Locale.ROOT).contains("domain="));
        assertThat(admin.get("/api/admin/v1/session").statusCode()).isEqualTo(200);

        // 错误密码与错误验证码统一提示
        Browser stranger = new Browser();
        HttpResponse<String> bad = stranger.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"wrong-password-123\",\"totp\":\"000000\"}");
        assertThat(bad.statusCode()).isEqualTo(401);
        assertThat(body(bad).get("code").asString()).isEqualTo("AUTH_LOGIN_FAILED");

        // 创建“自营运营”员工：没有系统设置权限
        HttpResponse<String> created = admin.post(
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"ops@example.test\",\"name\":\"Ops\",\"roleIds\":[\"2\"]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String opsId = body(created).get("accountId").asString();
        String initial = body(created).get("initialPassword").asString();
        Browser ops = new Browser();
        JsonNode opsFirst = body(ops.post(
                "/api/admin/v1/auth/login", "{\"email\":\"ops@example.test\",\"password\":\"" + initial + "\"}"));
        JsonNode opsLogin = body(ops.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + opsFirst.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(opsFirst.get("totpSecret").asString(), 0) + "\"}"));
        assertThat(opsLogin.get("session").get("mustChangePassword").asBoolean())
                .isTrue();
        assertThat(opsLogin.get("session").get("permissions").toString())
                .contains("product:offer")
                // 运营管订单与运费模板、看经营指标（变更 iteration-5 #771、#772）
                .contains(
                        "\"trade:order:read\"",
                        "\"trade:order:operate\"",
                        "\"fulfillment:setting\"",
                        "\"report:dashboard\"")
                .doesNotContain("system:account");
        assertThat(ops.get("/api/admin/v1/system/accounts").statusCode()).isEqualTo(403);
        assertThat(ops.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
        // 须先改密：改密之前有权限的业务接口也是 403，改密后放行（变更 iteration-5 #1027）
        assertThat(ops.get("/api/admin/v1/orders?size=1").statusCode()).isEqualTo(403);
        assertThat(ops.post(
                                "/api/admin/v1/auth/password",
                                "{\"currentPassword\":\"" + initial + "\",\"newPassword\":\"Staff-"
                                        + java.util.UUID.randomUUID() + "\"}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(ops.get("/api/admin/v1/orders?size=1").statusCode()).isEqualTo(200);
        assertThat(body(ops.get("/api/admin/v1/session"))
                        .get("mustChangePassword")
                        .asBoolean())
                .isFalse();
        // LOCAL 模式员工列表的邮箱不掩码（管理员要把初始密码交给本人；PASSPORT 模式才掩码，变更 iteration-5 #803）
        assertThat(admin.get("/api/admin/v1/system/accounts?size=100").body()).contains("\"ops@example.test\"");

        // 审计
        assertThat(body(admin.get("/api/admin/v1/system/audit-logs?action=system:account:create"))
                        .get("total")
                        .asLong())
                .isGreaterThanOrEqualTo(1);

        adminChangesParametersAndFeatureFlags(admin, ops);

        // 停用即下线；管理员不能停用自己
        assertThat(admin.post("/api/admin/v1/system/accounts/" + opsId + "/disable", null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(ops.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        String selfId = body(admin.get("/api/admin/v1/session")).get("staffId").asString();
        assertThat(admin.post("/api/admin/v1/system/accounts/" + selfId + "/disable", null)
                        .statusCode())
                .isEqualTo(403);

        // 员工会话 Cookie 与买家互不通用
        assertThat(admin.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);

        // 切回 LOCAL 之后残留的 Passport 会话（I3）：权限来自 Passport 授权，本地模式下不再认，吊销并 401
        String sid = admin.cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("SHOP_ADMIN_SID"))
                .map(c -> new String(
                        java.util.Base64.getDecoder().decode(c.getValue()), java.nio.charset.StandardCharsets.UTF_8))
                .findFirst()
                .orElseThrow();
        asPassportSession(sessions, sid);
        assertThat(admin.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        assertThat(sessions.findById(sid)).isNull();
    }

    @Autowired
    org.springframework.session.SessionRepository<? extends org.springframework.session.Session> sessions;

    static <S extends org.springframework.session.Session> void asPassportSession(
            org.springframework.session.SessionRepository<S> repo, String sid) {
        S s = repo.findById(sid);
        s.setAttribute("shop.authMode", "PASSPORT");
        repo.save(s);
    }

    /**
     * 一期收尾切片 F（变更 iteration-4 #396、#397，检查表 D1）：系统设置 / 参数与功能开关。无 system:config 403；列表；
     * 改参数按类型校验（400）、未登记的键 404、旧版本 409；修改后本实例立即生效（DbSysConfig 读到新值）；开关切换后 isOn 立即反映；
     * 非法规则 400；每次修改记审计（旧值 → 新值）。预置“运维”角色带 system:config。
     */
    void adminChangesParametersAndFeatureFlags(Browser admin, Browser noConfig) throws Exception {
        assertThat(noConfig.get("/api/admin/v1/system/configs").statusCode()).isEqualTo(403);
        assertThat(noConfig.send(
                                "PUT",
                                "/api/admin/v1/system/feature-flags/payment.reconcile",
                                "{\"enabled\":true,\"version\":0}",
                                true)
                        .statusCode())
                .isEqualTo(403);
        assertThat(jdbc.sql("SELECT JSON_CONTAINS(permissions, '\"system:config\"') FROM admin_role WHERE name = '运维'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        JsonNode list = body(admin.get("/api/admin/v1/system/configs"));
        JsonNode max = null;
        for (JsonNode c : list) {
            if (c.get("key").asString().equals("trade.address-change.max")) {
                max = c;
            }
        }
        assertThat(max).as(list.toString()).isNotNull();
        assertThat(max.get("valueType").asString()).isEqualTo("INT");
        int version = max.get("version").asInt();
        String old = max.get("value").asString();
        String path = "/api/admin/v1/system/configs/trade.address-change.max";

        HttpResponse<String> bad = admin.send("PUT", path, "{\"value\":\"two\",\"version\":" + version + "}", true);
        assertThat(bad.statusCode()).as(bad.body()).isEqualTo(400);
        assertThat(body(bad).get("code").asString()).isEqualTo("CONFIG_VALUE_INVALID");
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/system/configs/no.such.key",
                                "{\"value\":\"1\",\"version\":0}",
                                true)
                        .statusCode())
                .isEqualTo(404);
        HttpResponse<String> ok =
                admin.send("PUT", path, "{\"value\":\" 3 \",\"version\":" + version + ",\"reason\":\"UAT\"}", true);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(body(ok).get("oldValue").asString()).isEqualTo(old);
        assertThat(body(ok).get("newValue").asString()).isEqualTo("3");
        assertThat(sysConfig.get("trade.address-change.max")).contains("3");
        HttpResponse<String> stale = admin.send("PUT", path, "{\"value\":\"4\",\"version\":" + version + "}", true);
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(body(stale).get("code").asString()).isEqualTo("CONFIG_VERSION_CONFLICT");

        JsonNode flags = body(admin.get("/api/admin/v1/system/feature-flags"));
        JsonNode reconcile = null;
        for (JsonNode f : flags) {
            if (f.get("key").asString().equals("payment.reconcile")) {
                reconcile = f;
            }
        }
        assertThat(reconcile).as(flags.toString()).isNotNull();
        boolean wasOn = reconcile.get("enabled").asBoolean();
        int fv = reconcile.get("version").asInt();
        String fpath = "/api/admin/v1/system/feature-flags/payment.reconcile";
        assertThat(admin.send(
                                "PUT",
                                fpath,
                                "{\"enabled\":true,\"rules\":\"{\\\"percentage\\\":120}\",\"version\":" + fv + "}",
                                true)
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> on = admin.send("PUT", fpath, "{\"enabled\":" + !wasOn + ",\"version\":" + fv + "}", true);
        assertThat(on.statusCode()).as(on.body()).isEqualTo(200);
        assertThat(featureFlags.isOn("payment.reconcile", com.yuanyuan.common.config.FlagContext.empty()))
                .isEqualTo(!wasOn);
        HttpResponse<String> back =
                admin.send("PUT", fpath, "{\"enabled\":" + wasOn + ",\"version\":" + (fv + 1) + "}", true);
        assertThat(back.statusCode()).as(back.body()).isEqualTo(200);
        assertThat(featureFlags.isOn("payment.reconcile", com.yuanyuan.common.config.FlagContext.empty()))
                .isEqualTo(wasOn);
        // 还原参数
        assertThat(admin.send("PUT", path, "{\"value\":\"" + old + "\",\"version\":" + (version + 1) + "}", true)
                        .statusCode())
                .isEqualTo(200);

        JsonNode audits = body(admin.get("/api/admin/v1/system/audit-logs?action=system:config:update"));
        assertThat(audits.get("total").asLong()).isGreaterThanOrEqualTo(4);
        assertThat(audits.toString()).contains("trade.address-change.max").contains("payment.reconcile");
    }

    /** 与服务端一致的 TOTP；offset 以步长计（同一步长的码只能用一次，测试按需取下一个）。 */
    static String totp(String secret, int offset) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        long step = java.time.Instant.now().getEpochSecond() / 30 + offset;
        return (String) m.invoke(null, secret, step);
    }

    @Autowired
    com.yuanyuan.config.application.DbFeatureFlags featureFlags;

    @Autowired
    com.yuanyuan.config.application.DbSysConfig sysConfig;

    /**
     * 迭代 4 切片 4：买家站运行时设置（法律页面开关默认打开——上线前收尾 C #140、主体信息默认值与校验 #141、GA4 默认关闭、不下发 XSRF Cookie）→ 游客 Cookie 同意留证（不变不追加）
     * → Sec-GPC 强制退出出售 / 共享 → 游客退出请求（无需登录）与访问请求须登录 → 登录买家删除请求（登录即验证、45 天、回执邮件、幂等）
     * → 同意合并到账号取更严格的一方 → 我的请求列表。
     */
    @Test
    void privacyChoicesConsentGpcAndRightsRequests() throws Exception {
        Browser guest = new Browser();
        HttpResponse<String> settings = guest.get("/api/buyer/v1/site/settings");
        assertThat(settings.statusCode()).isEqualTo(200);
        assertThat(body(settings).get("legalPages").asBoolean()).isTrue();
        assertThat(body(settings).get("ga4MeasurementId").isNull()).isTrue();
        assertThat(body(settings).get("legalEntityName").asString()).isEqualTo("VoyageSeek LLC");
        assertThat(body(settings).get("legalContactEmail").asString()).isEqualTo("support@vsgoods.com");
        // 迁移 V202612222404 写入了用户提供的邮寄地址（PR #103 未同步本断言）
        assertThat(body(settings).get("legalAddress").asString()).isEqualTo("30 N Gould St Ste N, Sheridan, WY 82801");
        assertThat(settings.headers().firstValue("Cache-Control").orElse("")).contains("public");
        assertThat(settings.headers().allValues("Set-Cookie")).isEmpty();

        // 关闭开关、配置 GA4 衡量 ID 与地址后可读；非法 ID / 邮箱不下发，超长文本视为未配置
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'site.legal-pages'")
                .update();
        setGa4Id("G-TEST1234");
        setConfig("site.legal.address", "  100 Example St, Suite 1, Wilmington, DE 19801  ");
        featureFlags.invalidate();
        sysConfig.invalidate();
        settings = guest.get("/api/buyer/v1/site/settings");
        assertThat(body(settings).get("legalPages").asBoolean()).isFalse();
        assertThat(body(settings).get("ga4MeasurementId").asString()).isEqualTo("G-TEST1234");
        assertThat(body(settings).get("legalAddress").asString())
                .isEqualTo("100 Example St, Suite 1, Wilmington, DE 19801");
        setGa4Id("<script>");
        setConfig("site.legal.contact-email", "not an email");
        setConfig("site.legal.entity-name", "x".repeat(201));
        sysConfig.invalidate();
        settings = guest.get("/api/buyer/v1/site/settings");
        assertThat(body(settings).get("ga4MeasurementId").isNull()).isTrue();
        assertThat(body(settings).get("legalContactEmail").isNull()).isTrue();
        assertThat(body(settings).get("legalEntityName").isNull()).isTrue();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'site.legal-pages'")
                .update();
        setGa4Id("");
        setConfig("site.legal.address", "");
        setConfig("site.legal.contact-email", "support@vsgoods.com");
        setConfig("site.legal.entity-name", "VoyageSeek LLC");
        featureFlags.invalidate();
        sysConfig.invalidate();

        // 游客横幅：接受分析、拒绝广告 → 三条证据；重复保存不追加
        String visitor = "v-" + java.util.UUID.randomUUID();
        String consent = "{\"visitorId\":\"" + visitor
                + "\",\"analytics\":true,\"advertising\":false,\"textVersion\":\"cookie-v1\"}";
        HttpResponse<String> saved = guest.post("/api/buyer/v1/privacy/consents", consent);
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(body(saved).get("analytics").asBoolean()).isTrue();
        assertThat(body(saved).get("gpc").asBoolean()).isFalse();
        guest.post("/api/buyer/v1/privacy/consents", consent);
        assertThat(countConsent("VISITOR", visitor, null)).isEqualTo(3);
        assertThat(state("VISITOR", visitor, "ANALYTICS")).isEqualTo("GRANTED");

        // Sec-GPC：请求体同意广告也记为拒绝，来源 GPC
        HttpResponse<String> gpc = guest.send(
                "POST",
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"" + visitor
                        + "\",\"analytics\":true,\"advertising\":true,\"textVersion\":\"cookie-v1\"}",
                true,
                "Sec-GPC",
                "1");
        assertThat(body(gpc).get("advertising").asBoolean()).isFalse();
        assertThat(body(gpc).get("gpc").asBoolean()).isTrue();
        assertThat(state("VISITOR", visitor, "SALE_SHARING")).isEqualTo("DENIED");
        // 只回写 GPC（不带 analytics）：不写分析类，新访客只有广告与出售共享两条
        String gpcOnly = "v-" + java.util.UUID.randomUUID();
        guest.send(
                "POST",
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"" + gpcOnly + "\",\"advertising\":false,\"textVersion\":\"cookie-v1\"}",
                true,
                "Sec-GPC",
                "1");
        assertThat(countConsent("VISITOR", gpcOnly, null)).isEqualTo(2);
        assertThat(countConsent("VISITOR", gpcOnly, "ANALYTICS")).isZero();
        assertThat(state("VISITOR", gpcOnly, "SALE_SHARING")).isEqualTo("DENIED");
        // 横幅接受广告 → GRANTED（变化才追加）
        guest.post(
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"" + visitor
                        + "\",\"analytics\":true,\"advertising\":true,\"textVersion\":\"cookie-v1\"}");
        assertThat(state("VISITOR", visitor, "ADVERTISING")).isEqualTo("GRANTED");

        // 游客：访问请求须登录；退出请求直接完成并写同意
        HttpResponse<String> access = guest.post(
                "/api/buyer/v1/privacy/requests",
                "{\"requestId\":\"g-acc-" + visitor + "\",\"type\":\"ACCESS\",\"visitorId\":\"" + visitor + "\"}");
        assertThat(access.statusCode()).isEqualTo(401);
        assertThat(body(access).get("code").asString()).isEqualTo("USER_PRIVACY_SIGN_IN_REQUIRED");
        HttpResponse<String> optOut = guest.post(
                "/api/buyer/v1/privacy/requests",
                "{\"requestId\":\"g-opt-" + visitor + "\",\"type\":\"OPT_OUT_SALE\",\"visitorId\":\"" + visitor
                        + "\",\"jurisdiction\":\"ca\"}");
        assertThat(optOut.statusCode()).as(optOut.body()).isEqualTo(200);
        assertThat(body(optOut).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(state("VISITOR", visitor, "ADVERTISING")).isEqualTo("DENIED");
        assertThat(jdbc.sql("SELECT jurisdiction FROM privacy_request WHERE request_id = ?")
                        .param("g-opt-" + visitor)
                        .query(String.class)
                        .single())
                .isEqualTo("CA");
        assertThat(guest.post(
                                "/api/buyer/v1/privacy/requests",
                                "{\"requestId\":\"g-bad\",\"type\":\"OPT_OUT_SALE\",\"visitorId\":\"x\"}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(guest.post("/api/buyer/v1/privacy/requests", "{\"requestId\":\"g-bad2\",\"type\":\"NOPE\"}")
                        .statusCode())
                .isEqualTo(400);

        // 登录买家：更正请求登录即验证、45 天期限、回执邮件、同一 requestId 幂等
        // （删除请求会派发并去标识化账号，见 PrivacyRightsIntegrationTest；更正请求由运营处理、不派发事件，便于继续用这个账号）
        String email = "privacy.flow@example.test";
        loginBuyer(guest, email);
        String del = "{\"requestId\":\"u-del-" + visitor + "\",\"type\":\"CORRECT\"}";
        HttpResponse<String> deleted = guest.post("/api/buyer/v1/privacy/requests", del);
        assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(200);
        String requestNo = body(deleted).get("requestNo").asString();
        assertThat(body(deleted).get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(body(guest.post("/api/buyer/v1/privacy/requests", del))
                        .get("requestNo")
                        .asString())
                .isEqualTo(requestNo);
        assertThat(mail.last(email, requestNo).textBody()).contains("correct");
        assertThat(jdbc.sql("SELECT TIMESTAMPDIFF(DAY, received_at, due_at) FROM privacy_request WHERE request_no = ?")
                        .param(requestNo)
                        .query(Integer.class)
                        .single())
                .isEqualTo(45);
        assertThat(jdbc.sql("SELECT verification_status FROM privacy_request WHERE request_no = ?")
                        .param(requestNo)
                        .query(String.class)
                        .single())
                .isEqualTo("VERIFIED");

        // 登录后保存同意：账号与访客都留证，访客的拒绝合并到账号（取更严格）
        String userId = jdbc.sql("SELECT id FROM `user` WHERE email = ?")
                .param(email)
                .query(Long.class)
                .single()
                .toString();
        guest.post(
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"" + visitor
                        + "\",\"analytics\":false,\"advertising\":false,\"textVersion\":\"cookie-v1\"}");
        assertThat(state("USER", userId, "ANALYTICS")).isEqualTo("DENIED");
        assertThat(state("USER", userId, "SALE_SHARING")).isEqualTo("DENIED");

        HttpResponse<String> mine = guest.get("/api/buyer/v1/privacy/requests");
        assertThat(mine.statusCode()).isEqualTo(200);
        assertThat(body(mine).get(0).get("requestNo").asString()).isEqualTo(requestNo);
        // 退出登录后不能看列表
        assertThat(new Browser().get("/api/buyer/v1/privacy/requests").statusCode())
                .isEqualTo(401);
    }

    void setGa4Id(String value) {
        setConfig("web.ga4.measurement-id", value);
    }

    void setConfig(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
    }

    int countConsent(String type, String subject, String purpose) {
        return jdbc.sql("SELECT COUNT(*) FROM consent_record WHERE subject_type = ? AND subject_id = ?"
                        + (purpose == null ? "" : " AND purpose = '" + purpose + "'"))
                .params(type, subject)
                .query(Integer.class)
                .single();
    }

    String state(String type, String subject, String purpose) {
        return jdbc.sql("SELECT status FROM consent_state WHERE subject_type = ? AND subject_id = ? AND purpose = ?")
                .params(type, subject, purpose)
                .query(String.class)
                .single();
    }

    /**
     * 发给 to、主题含 subjectPart 的最后一封邮件。一律按主题找，不要取“最后一封”：注册后的欢迎邮件是异步发的，机器忙时会晚于验证码、回执到达，
     * 排到最后（platform-spi #942）。
     */
    static OutboundMessage lastMail(List<OutboundMessage> sent, String to, String subjectPart) {
        return sent.stream()
                .filter(m -> m.to().equals(to) && m.subject().contains(subjectPart))
                .reduce((a, b) -> b)
                .orElseThrow(() -> new AssertionError("no email to " + to + " with subject containing " + subjectPart));
    }

    static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(1);
    }

    @Autowired
    com.yuanyuan.notification.api.NotificationSendApi notifications;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    /**
     * 发信移出调用方事务（review 跟进 C，变更 iteration-4 #190）：事务内调用 sendNow 只登记到提交后发送，
     * 调用方回滚则不发、也不留发送日志；提交后发一封；再调用（含重投）按发送日志去重，不重复发信。
     */
    @Test
    void sendNowInsideATransactionSendsOnlyAfterCommitAndOnce() {
        String id = java.util.UUID.randomUUID().toString();
        String to = "rollback-" + id + "@example.com";
        var cmd = new com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand(
                "RB-" + id, "AUTH_NEW_DEVICE", "EMAIL", "BUYER", 9_000_001L, to, java.util.Map.of());
        tx.executeWithoutResult(st -> {
            assertThat(notifications.sendNow(cmd).status()).isEqualTo("PENDING");
            st.setRollbackOnly();
        });
        assertThat(mail.sent).noneMatch(m -> m.to().equals(to));
        assertThat(logStatus("RB-" + id)).isEmpty();

        tx.executeWithoutResult(st -> {
            notifications.sendNow(cmd);
            assertThat(mail.sent).as("not sent before commit").noneMatch(m -> m.to().equals(to));
        });
        assertThat(mail.sent.stream().filter(m -> m.to().equals(to)).count()).isEqualTo(1);
        assertThat(logStatus("RB-" + id)).containsExactly("SENT");

        assertThat(notifications.sendNow(cmd).status()).isEqualTo("SENT");
        tx.executeWithoutResult(
                st -> assertThat(notifications.sendNow(cmd).status()).isEqualTo("SENT"));
        assertThat(mail.sent.stream().filter(m -> m.to().equals(to)).count()).isEqualTo(1);
    }

    private List<String> logStatus(String requestId) {
        return jdbc.sql("SELECT status FROM notification_send_log WHERE event_id = ?")
                .param(requestId)
                .query(String.class)
                .list();
    }
}
