package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.BlockType;
import com.yuanyuan.user.api.RiskApi.RiskAssessRequest;
import com.yuanyuan.user.api.RiskApi.RiskAssessment;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 2 最小风控（MySQL + Redis 容器）：黑名单命中、频率超限、requestId 幂等（不重复计数）、Redis 超时按 ALLOW 降级、
 * 身份键稳定性（同一地址不同写法合并）、SEND_OTP / SIGN_UP 接入后的 HTTP 行为、管理后台接口（权限与审计）。
 * 各用例用不同的 IP / 场景，互不影响计数。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 邮件路由到本类注册的捕获供应商（消息渠道 SPI，变更 iteration-4 #220）
            "shop.messaging.routes.email=capture",
            // 买家会话每次请求都复核账号状态（缺省 5 分钟一次；变更 iteration-5 #701）
            "shop.auth.buyer-status-recheck=0s"
        })
@ActiveProfiles({"web", "test"})
class RiskIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379)
                    .withStartupAttempts(SharedContainers.STARTUP_ATTEMPTS);
        }

        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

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
            return AccountFlowIntegrationTest.lastMail(sent, to, subjectPart);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    RiskApi risk;

    @Autowired
    RiskAdminApi riskAdmin;

    @Autowired
    BuyerApi buyers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    CapturingEmailSender mail;

    final JsonMapper json = JsonMapper.builder().build();

    static RiskAssessRequest req(String requestId, RiskScene scene, String ip, Map<String, String> attrs) {
        return new RiskAssessRequest(requestId, scene, "VISITOR", "v-" + ip, null, null, ip, null, null, attrs);
    }

    static String rid() {
        return UUID.randomUUID().toString();
    }

    /** 人机验证关闭（默认）时上线加固信号只记原因码，不升级为 CHALLENGE（否则等于拒绝；变更 iteration-4 #324）。 */
    @Test
    void signalsOnlyRecordReasonsWhenHumanVerificationIsOff() {
        RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                rid(),
                RiskScene.SIGN_UP,
                "VISITOR",
                "x",
                "someone@mailinator.com",
                null,
                "203.0.113.141",
                null,
                null,
                Map.of()));
        assertThat(a.verdict()).isEqualTo(RiskVerdict.ALLOW);
        assertThat(a.reasonCodes()).contains("DISPOSABLE_EMAIL");
        assertThat(risk.challengeConfig().provider()).isNull();
    }

    @Test
    void blocklistHitBlocksAndRemovalRestores() {
        Long id = riskAdmin.addBlock(
                new RiskAdminApi.AddBlockCommand(rid(), BlockType.IP, "203.0.113.007", "card testing", null, 1L));
        // 幂等：同值再加返回同一条
        assertThat(riskAdmin.addBlock(
                        new RiskAdminApi.AddBlockCommand(rid(), BlockType.IP, "203.0.113.7", "again", null, 1L)))
                .isEqualTo(id);
        assertThat(risk.isBlocked(BlockType.IP, " 203.0.113.7 ")).isTrue();
        assertThat(jdbc.sql("SELECT value_display FROM risk_blocklist WHERE id = ?")
                        .param(id)
                        .query(String.class)
                        .single())
                .doesNotContain("113.7");

        RiskAssessment a = risk.assess(req(rid(), RiskScene.SUBMIT_ORDER, "203.0.113.7", Map.of()));
        assertThat(a.verdict()).isEqualTo(RiskVerdict.BLOCK);
        assertThat(a.reasonCodes()).containsExactly("BLOCKLIST_IP");
        assertThat(a.score()).isEqualTo(100);

        // 支付方式身份（CONFIRM_PAYMENT 经 attributes 传入）
        riskAdmin.addBlock(
                new RiskAdminApi.AddBlockCommand(rid(), BlockType.CARD, "CARD:fp_stolen_1", "chargeback", null, 1L));
        RiskAssessment pay = risk.assess(req(
                rid(),
                RiskScene.CONFIRM_PAYMENT,
                "198.51.100.10",
                Map.of(RiskApi.ATTR_PAYMENT_TYPE, "card", RiskApi.ATTR_PAYMENT_HASH, "fp_stolen_1")));
        assertThat(pay.verdict()).isEqualTo(RiskVerdict.BLOCK);
        assertThat(pay.reasonCodes()).containsExactly("BLOCKLIST_CARD");

        riskAdmin.removeBlock(id, 1L, "false positive");
        riskAdmin.removeBlock(id, 1L, "again"); // 已移除再移除无副作用
        assertThat(risk.isBlocked(BlockType.IP, "203.0.113.7")).isFalse();
        assertThat(risk.assess(req(rid(), RiskScene.SUBMIT_ORDER, "203.0.113.7", Map.of()))
                        .verdict())
                .isEqualTo(RiskVerdict.ALLOW);
        // 重新拉黑：重新激活同一行
        assertThat(riskAdmin.addBlock(
                        new RiskAdminApi.AddBlockCommand(rid(), BlockType.IP, "203.0.113.7", "back", null, 1L)))
                .isEqualTo(id);
        assertThat(risk.isBlocked(BlockType.IP, "203.0.113.7")).isTrue();
        // 审计：加入、移除、重新加入各一条（幂等的重复操作不记）
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action LIKE 'risk:block:%' AND target_id = ?")
                        .param(String.valueOf(id))
                        .query(Long.class)
                        .single())
                .isEqualTo(3L);
        assertThat(jdbc.sql("SELECT detail FROM operation_log WHERE action = 'risk:block:add' LIMIT 1")
                        .query(String.class)
                        .single())
                .doesNotContain("203.0.113.7");

        // 到期读时判定：已过期的记录不再命中
        jdbc.sql("UPDATE risk_blocklist SET expires_at = '2020-01-01' WHERE id = ?")
                .param(id)
                .update();
        assertThat(risk.isBlocked(BlockType.IP, "203.0.113.7")).isFalse();
        assertThat(risk.isBlocked(BlockType.IP, "not-an-ip")).isFalse();
        assertThat(risk.isBlocked(null, "x")).isFalse();
    }

    @Test
    void velocityExceedsThresholdThenChallengesAndBlocks() {
        riskAdmin.updateConfig(
                "velocity.REDEEM_CODE",
                Map.of("rules", List.of(Map.of("dim", "IP", "window", "1m", "challengeAt", 2, "blockAt", 3))),
                1L);
        String ip = "192.0.2.50";
        assertThat(risk.assess(req(rid(), RiskScene.REDEEM_CODE, ip, Map.of())).verdict())
                .isEqualTo(RiskVerdict.ALLOW);
        assertThat(risk.assess(req(rid(), RiskScene.REDEEM_CODE, ip, Map.of())).verdict())
                .isEqualTo(RiskVerdict.ALLOW);
        RiskAssessment third = risk.assess(req(rid(), RiskScene.REDEEM_CODE, ip, Map.of()));
        assertThat(third.verdict()).isEqualTo(RiskVerdict.CHALLENGE);
        assertThat(third.reasonCodes()).containsExactly("VELOCITY_IP");
        assertThat(third.challengeProvider()).isNull(); // 迭代 2 未启用人机验证
        assertThat(risk.assess(req(rid(), RiskScene.REDEEM_CODE, ip, Map.of())).verdict())
                .isEqualTo(RiskVerdict.BLOCK);
        // 其他 IP 不受影响；计数键按设计格式
        assertThat(risk.assess(req(rid(), RiskScene.REDEEM_CODE, "192.0.2.51", Map.of()))
                        .verdict())
                .isEqualTo(RiskVerdict.ALLOW);
        assertThat(redis.keys("risk:v:REDEEM_CODE:IP:*")).hasSize(2);
        // 判定记录可按场景与结论查询，IP 掩码
        var page = riskAdmin.listDecisions(
                new RiskAdminApi.RiskDecisionQuery(RiskScene.REDEEM_CODE, RiskVerdict.BLOCK, null, null, null),
                new com.yuanyuan.common.PageQuery(1, 20));
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items().getFirst().ipMasked()).doesNotContain("2.50");
        assertThat(riskAdmin.listConfigs()).anySatisfy(c -> {
            assertThat(c.key()).isEqualTo("velocity.REDEEM_CODE");
            assertThat(c.defaultValue()).isFalse();
        });
        // 没有规则的场景只查黑名单
        for (int i = 0; i < 5; i++) {
            assertThat(risk.assess(req(rid(), RiskScene.CLAIM_COUPON, ip, Map.of()))
                            .verdict())
                    .isEqualTo(RiskVerdict.ALLOW);
        }
    }

    @Test
    void sameRequestIdIsIdempotentAndCountsOnce() {
        riskAdmin.updateConfig(
                "velocity.ORDER_ADDRESS_CHANGE",
                Map.of("rules", List.of(Map.of("dim", "IP", "window", "1h", "challengeAt", 1))),
                1L);
        String requestId = rid();
        String ip = "192.0.2.60";
        RiskAssessment first = risk.assess(req(requestId, RiskScene.ORDER_ADDRESS_CHANGE, ip, Map.of()));
        RiskAssessment again = risk.assess(req(requestId, RiskScene.ORDER_ADDRESS_CHANGE, ip, Map.of()));
        assertThat(again).isEqualTo(first);
        assertThat(first.verdict()).isEqualTo(RiskVerdict.ALLOW);
        String key = redis.keys("risk:v:ORDER_ADDRESS_CHANGE:IP:*").iterator().next();
        assertThat(redis.opsForValue().get(key)).isEqualTo("1");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_decision WHERE request_id = ?")
                        .param(requestId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 新请求才计数：第二次超过阈值 1
        assertThat(risk.assess(req(rid(), RiskScene.ORDER_ADDRESS_CHANGE, ip, Map.of()))
                        .verdict())
                .isEqualTo(RiskVerdict.CHALLENGE);
        assertThat(risk.verifyChallenge(requestId, "token", ip)).isFalse();
    }

    /**
     * 同一 requestId 并发判定只计一次（core 组发现；变更 iteration-4 #197）：assess 先查判定记录，并发请求都查不到、都会走到计数；
     * 计数前 SET NX 占位，没占到的只读计数，计数键只 +1，判定记录一条，各方结果一致。
     */
    @Test
    void concurrentAssessWithTheSameRequestIdCountsOnce() throws Exception {
        riskAdmin.updateConfig(
                "velocity.ORDER_ADDRESS_CHANGE",
                Map.of("rules", List.of(Map.of("dim", "IP", "window", "1h", "challengeAt", 1))),
                1L);
        String requestId = rid();
        String ip = "192.0.2.61";
        java.util.Set<String> before = redis.keys("risk:v:ORDER_ADDRESS_CHANGE:IP:*");
        int n = 8;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        try {
            List<java.util.concurrent.Future<RiskAssessment>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return risk.assess(req(requestId, RiskScene.ORDER_ADDRESS_CHANGE, ip, Map.of()));
                }));
            }
            start.countDown();
            List<RiskAssessment> results = new java.util.ArrayList<>();
            for (var f : futures) {
                results.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertThat(results).allSatisfy(r -> assertThat(r.verdict()).isEqualTo(RiskVerdict.ALLOW));
        } finally {
            pool.shutdownNow();
        }
        java.util.Set<String> created = new java.util.HashSet<>(redis.keys("risk:v:ORDER_ADDRESS_CHANGE:IP:*"));
        created.removeAll(before);
        assertThat(created)
                .singleElement()
                .satisfies(k -> assertThat(redis.opsForValue().get(k)).isEqualTo("1"));
        assertThat(redis.hasKey("risk:req:" + requestId)).isTrue();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_decision WHERE request_id = ?")
                        .param(requestId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Autowired
    org.springframework.context.ApplicationEventPublisher publisher;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    static RiskAssessRequest payAs(long buyerId) {
        return new RiskAssessRequest(
                rid(),
                RiskScene.CONFIRM_PAYMENT,
                "BUYER",
                String.valueOf(buyerId),
                null,
                null,
                "198.51.100.9",
                null,
                null,
                Map.of());
    }

    /** 拒付风控打标（变更 iteration-4 #133）：DisputeOpened / EarlyFraudWarningReceived 按账号记风险事件，付款确认判定加分。 */
    @Test
    void chargebackHistoryRaisesPaymentRisk() {
        long blocked = 9_100_000_001L;
        long single = 9_100_000_002L;
        long sameOrder = 9_100_000_003L;
        com.yuanyuan.common.Money m = com.yuanyuan.common.Money.usd("10.00");
        var d1 = new com.yuanyuan.events.payment.DisputeOpened(
                rid(),
                "DPR1",
                java.time.Instant.now(),
                "DPR1",
                "PAYR1",
                "POR1",
                "TR1",
                m,
                "fraudulent",
                null,
                blocked,
                "self.vsmall.2c");
        var w1 = new com.yuanyuan.events.payment.EarlyFraudWarningReceived(
                rid(),
                "issfr_r2",
                java.time.Instant.now(),
                "PAYR2",
                "POR2",
                "TR2",
                "issfr_r2",
                "made_with_stolen_card",
                blocked,
                "self.vsmall.2c");
        var d2 = new com.yuanyuan.events.payment.DisputeOpened(
                rid(),
                "DPR3",
                java.time.Instant.now(),
                "DPR3",
                "PAYR3",
                "POR3",
                "TR3",
                m,
                "fraudulent",
                null,
                single,
                "self.vsmall.2c");
        var w3 = new com.yuanyuan.events.payment.EarlyFraudWarningReceived(
                rid(),
                "issfr_r4",
                java.time.Instant.now(),
                "PAYR4",
                "POR4",
                "TR4",
                "issfr_r4",
                "made_with_stolen_card",
                sameOrder,
                "self.vsmall.2c");
        var d4 = new com.yuanyuan.events.payment.DisputeOpened(
                rid(),
                "DPR4",
                java.time.Instant.now(),
                "DPR4",
                "PAYR4",
                "POR4",
                "TR4",
                m,
                "fraudulent",
                null,
                sameOrder,
                "self.vsmall.2c");
        // 无 userId（旧构造 / 非买家付款）不记
        var anonymous = new com.yuanyuan.events.payment.DisputeOpened(
                rid(),
                "DPR5",
                java.time.Instant.now(),
                "DPR5",
                "PAYR5",
                "POR5",
                "TR5",
                m,
                "fraudulent",
                null,
                null,
                "self.vsmall.2c");
        tx.executeWithoutResult(st -> List.of(d1, w1, d2, w3, d4, anonymous, d1).forEach(publisher::publishEvent));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT COUNT(*) FROM chargeback_risk_event WHERE user_id IN (?, ?, ?)")
                                        .params(blocked, single, sameOrder)
                                        .query(Long.class)
                                        .single())
                        .isEqualTo(5L));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chargeback_risk_event WHERE ref_no = 'DPR5'")
                        .query(Long.class)
                        .single())
                .isZero();

        // 拒付 60 + 另一笔预警 35 = 95 ≥ 75 → BLOCK
        RiskAssessment b = risk.assess(payAs(blocked));
        assertThat(b.verdict()).isEqualTo(RiskVerdict.BLOCK);
        assertThat(b.reasonCodes()).contains("CHARGEBACK_HISTORY");
        assertThat(b.score()).isEqualTo(100);
        // 一次拒付 60 分：放行，但风险分与原因码可见
        RiskAssessment s1 = risk.assess(payAs(single));
        assertThat(s1.verdict()).isEqualTo(RiskVerdict.ALLOW);
        assertThat(s1.score()).isEqualTo(60);
        assertThat(s1.reasonCodes()).contains("CHARGEBACK_HISTORY");
        // 同一父单的预警与拒付只按较重者计 60 分
        assertThat(risk.assess(payAs(sameOrder)).score()).isEqualTo(60);
        // 只影响付款确认：下单场景不加分
        assertThat(risk.assess(new RiskAssessRequest(
                                rid(),
                                RiskScene.SUBMIT_ORDER,
                                "BUYER",
                                String.valueOf(blocked),
                                null,
                                null,
                                "198.51.100.10",
                                null,
                                null,
                                Map.of()))
                        .reasonCodes())
                .doesNotContain("CHARGEBACK_HISTORY");
    }

    @Test
    void redisStallDegradesToAllowWithinTimeout() throws Exception {
        riskAdmin.updateConfig(
                "velocity.CONFIRM_PAYMENT",
                Map.of("rules", List.of(Map.of("dim", "IP", "window", "1m", "blockAt", 1))),
                1L);
        riskAdmin.updateConfig("assess.timeout-ms", Map.of("value", 100), 1L);
        // 暂停 Redis 处理全部命令 1.5 秒：计数调用阻塞，assess 按超时阈值返回
        redisContainer.execInContainer("redis-cli", "CLIENT", "PAUSE", "1500", "ALL");
        long start = System.nanoTime();
        String requestId = rid();
        RiskAssessment a = risk.assess(req(requestId, RiskScene.CONFIRM_PAYMENT, "192.0.2.70", Map.of()));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertThat(a.verdict()).isEqualTo(RiskVerdict.ALLOW);
        assertThat(a.reasonCodes()).containsExactly("RISK_DEGRADED");
        assertThat(elapsedMs).isLessThan(1000);
        assertThat(jdbc.sql("SELECT reasons FROM risk_decision WHERE request_id = ?")
                        .param(requestId)
                        .query(String.class)
                        .single())
                .contains("RISK_DEGRADED");
        Thread.sleep(1700);
        // 暂停结束后应用的 Redis 连接可能还在消化排队命令：等到应用侧读写恢复，避免后续用例（如 SEND_OTP 冷却）偶发 500 ms 超时
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            try {
                redis.opsForValue().get("risk-it:ping");
                break;
            } catch (RuntimeException e) {
                if (System.currentTimeMillis() > deadline) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
        riskAdmin.updateConfig("assess.timeout-ms", Map.of("value", 150), 1L);
    }

    @Test
    void identityKeysAreStableAndMergeSameAddress() {
        long userId = createUser();
        var a1 = buyers.saveAddress(
                userId,
                new BuyerApi.SaveAddressCommand(
                        null,
                        new BuyerApi.Address(
                                "Ann Lee",
                                "4155550123",
                                "US",
                                "CA",
                                "San Jose",
                                "500 Market Street",
                                "Suite 9",
                                "95112"),
                        true,
                        false,
                        null));
        var a2 = buyers.saveAddress(
                userId,
                new BuyerApi.SaveAddressCommand(
                        null,
                        new BuyerApi.Address(
                                "A. Lee",
                                "4155550199",
                                "US",
                                "ca",
                                "SAN JOSE",
                                "500 MARKET ST.",
                                "STE 9",
                                "95112-0001"),
                        true,
                        false,
                        null));
        var payment = new RiskApi.PaymentIdentity("CARD", "fp_abc");
        RiskApi.IdentityKeys k1 = risk.identityKeys(userId, a1.id(), "dev-123", payment);
        RiskApi.IdentityKeys k2 =
                risk.identityKeys(userId, a2.id(), " dev-123 ", new RiskApi.PaymentIdentity("card", "fp_abc"));
        assertThat(k1).isEqualTo(k2);
        assertThat(k1.nonNull()).hasSize(4).allSatisfy(h -> assertThat(h).hasSize(64));
        assertThat(risk.identityKeys(userId, a1.id(), "dev-123", payment)).isEqualTo(k1);
        assertThat(risk.identityKeys(userId + 1, a1.id(), null, null).addressHash())
                .isNull(); // 不是本人的地址
        assertThat(risk.identityKeys(null, null, null, null).nonNull()).isEmpty();

        // 后台按原文拉黑地址：与地址簿的写法无关
        riskAdmin.addBlock(new RiskAdminApi.AddBlockCommand(
                rid(), BlockType.ADDRESS, "500 Market St|Ste 9|San Jose|CA|95112", "reshipper", null, 1L));
        assertThat(risk.isBlocked(BlockType.ADDRESS, "500 market street|suite 9|san jose|ca|95112"))
                .isTrue();
        RiskAssessment a = risk.assess(new RiskAssessRequest(
                rid(),
                RiskScene.SUBMIT_ORDER,
                "BUYER",
                String.valueOf(userId),
                null,
                a2.id(),
                "192.0.2.80",
                null,
                null,
                Map.of(RiskApi.ATTR_LOW_STOCK, "true")));
        assertThat(a.verdict()).isEqualTo(RiskVerdict.BLOCK);
        assertThat(a.reasonCodes()).containsExactly("BLOCKLIST_ADDRESS");
        assertThat(risk.refundRisk(userId).level()).isEqualTo("LOW");
    }

    private long createUser() {
        loginBuyer(new Browser("192.0.2.90"), "identity.user@example.test");
        return jdbc.sql("SELECT id FROM `user` WHERE email = 'identity.user@example.test'")
                .query(Long.class)
                .single();
    }

    @Autowired
    com.yuanyuan.common.job.JobHeartbeat heartbeat;

    /** 判定记录保留 90 天：worker 任务只删过期记录（任务只在 worker 角色装配，这里直接构造）。 */
    @Test
    void purgeJobDeletesDecisionsOlderThan90Days() throws Exception {
        String sql = "INSERT INTO risk_decision (id, scene, actor_type, actor_id, decision, reasons, score, request_id,"
                + " created_at) VALUES (?, 'SEND_OTP', 'VISITOR', 'x', 'ALLOW', '[]', 0, ?, ?)";
        java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
        jdbc.sql(sql).params(9_000_000_001L, "purge-old", now.minusDays(91)).update();
        jdbc.sql(sql).params(9_000_000_002L, "purge-new", now.minusDays(89)).update();
        Class<?> type = Class.forName("com.yuanyuan.user.application.RiskDecisionPurgeJob");
        var ctor = type.getDeclaredConstructor(
                JdbcClient.class, com.yuanyuan.common.job.JobHeartbeat.class, java.time.Clock.class);
        ctor.setAccessible(true);
        Object job = ctor.newInstance(jdbc, heartbeat, java.time.Clock.systemUTC());
        var purge = type.getMethod("purge");
        purge.setAccessible(true);
        purge.invoke(job);
        assertThat(jdbc.sql("SELECT request_id FROM risk_decision WHERE request_id LIKE 'purge-%'")
                        .query(String.class)
                        .list())
                .containsExactly("purge-new");
    }

    // ---------- HTTP：SEND_OTP / SIGN_UP 接入 ----------

    @Test
    void sendOtpGoesThroughRiskWithIteration1Limit() throws Exception {
        awaitFreshHourWindow();
        Browser b = new Browser("198.51.100.20");
        for (int i = 1; i <= 20; i++) {
            HttpResponse<String> r =
                    b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"rate" + i + "@example.test\"}");
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        }
        HttpResponse<String> limited = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"rate21@example.test\"}");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(body(limited).get("code").asString()).isEqualTo("RISK_CHALLENGE_REQUIRED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        // 按小时窗口剩余秒数给出真实等待时间（UAT E22，变更 iteration-5 #754）
        long retryAfter = body(limited).get("details").get("retryAfterSeconds").asLong();
        assertThat(retryAfter).isBetween(1L, 3600L);
        assertThat(limited.headers().firstValue("Retry-After")).contains(String.valueOf(retryAfter));
        assertThat(body(limited).get("message").asString()).startsWith("Too many attempts. Please try again in ");
        // 判定记录：ACTIVE 用户以外为 VISITOR，actor_id 为邮箱哈希而不是邮箱
        assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_decision WHERE scene = 'SEND_OTP' AND decision = 'CHALLENGE'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_decision WHERE actor_id LIKE '%@%'")
                        .query(Long.class)
                        .single())
                .isZero();

        // 邮箱域名黑名单：403，通用文案
        riskAdmin.addBlock(new RiskAdminApi.AddBlockCommand(
                rid(), BlockType.EMAIL_DOMAIN, "@throwaway.test", "disposable", null, 1L));
        HttpResponse<String> blocked =
                new Browser("198.51.100.21").post("/api/buyer/v1/auth/otp/send", "{\"email\":\"bot@ThrowAway.test\"}");
        assertThat(blocked.statusCode()).isEqualTo(403);
        assertThat(body(blocked).get("code").asString()).isEqualTo("RISK_BLOCKED");
    }

    /**
     * 每小时限频是按整点对齐的固定窗口：离整点不到 30 秒时等过整点再测，免得 21 次请求落在两个窗口里、第 21 次没被限住。
     * 每晚全量 02:30 开始，后端测试正好跨过整点（2026-12-31 的失败，issue #815）。
     */
    private static void awaitFreshHourWindow() throws InterruptedException {
        long hour = 3_600_000L;
        long left = hour - System.currentTimeMillis() % hour;
        if (left < 30_000L) {
            Thread.sleep(left + 200L);
        }
    }

    /** 来源 IP 只信任已知代理（迭代 4 #120，自查 U-02）：伪造的左侧 X-Forwarded-For 与 Forwarded 不改变识别的 IP。 */
    @Test
    void spoofedForwardedHeadersCannotChangeTheClientIp() throws Exception {
        Long blockId = riskAdmin.addBlock(
                new RiskAdminApi.AddBlockCommand(rid(), BlockType.IP, "198.51.100.77", "abuse", null, 1L));
        // 经可信代理：真实客户端是最右侧的不可信地址（网关 / ALB 追加），左侧是客户端自己伪造的
        HttpResponse<String> real = new Browser("6.6.6.6, 198.51.100.77")
                .post("/api/buyer/v1/auth/otp/send", "{\"email\":\"xff1@example.test\"}");
        assertThat(real.statusCode()).as(real.body()).isEqualTo(403);
        assertThat(body(real).get("code").asString()).isEqualTo("RISK_BLOCKED");
        // 被拉黑的地址把自己伪装成别人：伪造值在左侧，取到的仍是真实地址 → 拦截
        HttpResponse<String> disguised = new Browser("203.0.113.80, 198.51.100.77")
                .post("/api/buyer/v1/auth/otp/send", "{\"email\":\"xff2@example.test\"}");
        assertThat(disguised.statusCode()).isEqualTo(403);
        // 反过来：正常客户端在左侧伪造被拉黑的地址，不受影响（旧实现取最左值，会误判或被利用嫁祸）
        HttpResponse<String> framed = new Browser("198.51.100.77, 203.0.113.81")
                .post("/api/buyer/v1/auth/otp/send", "{\"email\":\"xff3@example.test\"}");
        assertThat(framed.statusCode()).as(framed.body()).isEqualTo(200);
        // Forwarded: for= 一律不采信（Spring 原先优先于 X-Forwarded-For）
        Browser b = new Browser("203.0.113.82");
        b.get("/api/buyer/v1/auth/providers");
        HttpResponse<String> forwarded = b.http.send(
                HttpRequest.newBuilder(b.uri("/api/buyer/v1/auth/otp/send"))
                        .header("Content-Type", "application/json")
                        .header("X-Forwarded-For", "203.0.113.82")
                        .header("Forwarded", "for=198.51.100.77")
                        .header("X-XSRF-TOKEN", b.xsrf())
                        .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"xff4@example.test\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(forwarded.statusCode()).as(forwarded.body()).isEqualTo(200);
        riskAdmin.removeBlock(blockId, 1L, "done");
    }

    @Test
    void signUpIsAssessedBeforeTheCodeIsConsumed() throws Exception {
        Browser b = new Browser("198.51.100.30");
        String email = "newbie@later-blocked.test";
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = match(mail.last(email, "verification code").subject(), "(\\d{6})");
        Long blockId = riskAdmin.addBlock(new RiskAdminApi.AddBlockCommand(
                rid(), BlockType.EMAIL_DOMAIN, "later-blocked.test", "abuse", null, 1L));
        String verify =
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}";
        HttpResponse<String> denied = b.post("/api/buyer/v1/auth/otp/verify", verify);
        assertThat(denied.statusCode()).as(denied.body()).isEqualTo(403);
        assertThat(body(denied).get("code").asString()).isEqualTo("RISK_BLOCKED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM `user` WHERE email = ?")
                        .param(email)
                        .query(Long.class)
                        .single())
                .isZero();
        // 验证码未被消费：解除后同一个码可完成注册
        riskAdmin.removeBlock(blockId, 1L, "appeal");
        HttpResponse<String> ok = b.post("/api/buyer/v1/auth/otp/verify", verify);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(body(ok).get("newlyRegistered").asBoolean()).isTrue();
        assertThat(jdbc.sql("SELECT decision FROM risk_decision WHERE request_id LIKE ? ORDER BY id")
                        .param("signup-otp-" + challengeId + "-%")
                        .query(String.class)
                        .list())
                .containsExactly("BLOCK", "ALLOW");
    }

    // ---------- HTTP：管理后台 ----------

    /** 管理员会话在同一测试上下文内复用：TOTP 只能绑定一次，同一时间窗内重放同一验证码会被拒。 */
    static Browser adminSession;

    Browser admin() throws Exception {
        if (adminSession == null) {
            Browser admin = new Browser("10.9.0.1");
            JsonNode first = body(admin.post(
                    "/api/admin/v1/auth/login",
                    "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
            HttpResponse<String> enrolled = admin.post(
                    "/api/admin/v1/auth/mfa/enroll",
                    "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                            + AccountFlowIntegrationTest.totp(
                                    first.get("totpSecret").asString(), 0) + "\"}");
            assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
            adminSession = admin;
        }
        return adminSession;
    }

    @Test
    void adminManagesBlocklistConfigsAndDecisions() throws Exception {
        Browser admin = admin();

        HttpResponse<String> added = admin.post(
                "/api/admin/v1/risk/blocks",
                "{\"type\":\"DEVICE\",\"value\":\"device-http-123456\",\"reason\":\"bot farm\"}");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(201);
        String blockId = body(added).get("id").asString();
        HttpResponse<String> invalid =
                admin.post("/api/admin/v1/risk/blocks", "{\"type\":\"IP\",\"value\":\"not-an-ip\",\"reason\":\"x\"}");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(body(invalid).get("code").asString()).isEqualTo("RISK_BLOCK_INVALID");

        JsonNode list = body(admin.get("/api/admin/v1/risk/blocks?type=DEVICE"));
        assertThat(list.get("total").asLong()).isEqualTo(1);
        assertThat(list.get("items").get(0).get("valueDisplay").asString()).isEqualTo("device***");
        assertThat(list.get("items").get(0).get("id").isString()).isTrue();

        HttpResponse<String> put = admin.send(
                "PUT",
                "/api/admin/v1/risk/configs/velocity.SIGN_UP",
                "{\"value\":{\"rules\":[{\"dim\":\"IP\",\"window\":\"1h\",\"challengeAt\":50}]}}");
        assertThat(put.statusCode()).as(put.body()).isEqualTo(204);
        HttpResponse<String> badPut =
                admin.send("PUT", "/api/admin/v1/risk/configs/velocity.UNKNOWN", "{\"value\":{\"rules\":[]}}");
        assertThat(badPut.statusCode()).isEqualTo(400);
        JsonNode configs = body(admin.get("/api/admin/v1/risk/configs"));
        assertThat(configs.toString()).contains("velocity.SIGN_UP").contains("assess.timeout-ms");

        assertThat(admin.post("/api/admin/v1/risk/blocks/" + blockId + "/remove", "{\"reason\":\"ok\"}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(admin.post("/api/admin/v1/risk/blocks/999/remove", null).statusCode())
                .isEqualTo(404);
        assertThat(admin.get("/api/admin/v1/risk/decisions?scene=SEND_OTP&page=1&size=5")
                        .statusCode())
                .isEqualTo(200);
        JsonNode audits = body(admin.get("/api/admin/v1/system/audit-logs?action=risk:config:update"));
        assertThat(audits.get("total").asLong()).isGreaterThanOrEqualTo(1);

        // 没有登录的请求被拒
        assertThat(new Browser("10.9.0.2").get("/api/admin/v1/risk/blocks").statusCode())
                .isEqualTo(401);
    }

    /**
     * 买家封禁与解封（E10，变更 iteration-5 #700–#704）：后台按邮箱精确查到买家（邮箱掩码）→ 封禁（原因必填、版本冲突 409、审计）→
     * 该买家已有会话立即失效（须登录接口 401）、不能再登录 → 详情有操作记录 → 解封后可重新登录；绕过后台直接改库封禁，
     * 下一次请求的会话复核即吊销会话。权限：客服只有 user:read，客服主管有 user:ban（迁移 V202612226901）。
     */
    @Test
    void bannedBuyerSessionsDieImmediatelyAndUnbanRestoresSignIn() throws Exception {
        Browser admin = admin();
        String email = "ban.target@example.test";
        Browser phone = new Browser("10.9.3.1");
        Browser laptop = new Browser("10.9.3.2");
        String userId = loginBuyer(phone, email);
        loginBuyer(laptop, email);
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
        assertThat(laptop.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(200);

        // 改昵称（E11）：显示名随之更新
        HttpResponse<String> renamed =
                phone.send("PUT", "/api/buyer/v1/account/profile", "{\"nickname\":\"  Ban   Target \"}");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(body(renamed).get("nickname").asString()).isEqualTo("Ban Target");
        assertThat(body(phone.get("/api/buyer/v1/auth/session"))
                        .get("displayName")
                        .asString())
                .isEqualTo("Ban Target");
        assertThat(body(laptop.get("/api/buyer/v1/auth/session"))
                        .get("displayName")
                        .asString())
                .isEqualTo("Ban Target");
        HttpResponse<String> badName =
                phone.send("PUT", "/api/buyer/v1/account/profile", "{\"nickname\":\"a\\u200Bb\"}");
        assertThat(badName.statusCode()).isEqualTo(400);
        assertThat(body(badName).get("code").asString()).isEqualTo("USER_PROFILE_INVALID");

        // 查询：邮箱精确匹配（大小写不敏感），只返回掩码
        JsonNode found = body(admin.post("/api/admin/v1/buyers/search", "{\"email\":\"Ban.Target@Example.test\"}"));
        assertThat(found.get("total").asLong()).isEqualTo(1);
        JsonNode item = found.get("items").get(0);
        assertThat(item.get("userId").asString()).isEqualTo(userId);
        assertThat(item.get("maskedEmail").asString()).isEqualTo("b***@example.test");
        assertThat(found.toString()).doesNotContain("ban.target@");
        assertThat(item.get("status").asString()).isEqualTo("NORMAL");
        int version = item.get("version").asInt();
        assertThat(body(admin.post(
                                "/api/admin/v1/buyers/search", "{\"userId\":\"" + userId + "\",\"status\":\"NORMAL\"}"))
                        .get("total")
                        .asLong())
                .isEqualTo(1);

        // 原因必填、旧版本 409
        assertThat(admin.post("/api/admin/v1/buyers/" + userId + "/ban", "{\"reason\":\" \"}")
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> stale = admin.post(
                "/api/admin/v1/buyers/" + userId + "/ban", "{\"reason\":\"fraud\",\"version\":" + (version + 5) + "}");
        assertThat(stale.statusCode()).as(stale.body()).isEqualTo(409);
        // 版本冲突与状态冲突分开（UAT E31，变更 iteration-5 #750）
        assertThat(body(stale).get("code").asString()).isEqualTo("COMMON_CONFLICT");

        HttpResponse<String> banned = admin.post(
                "/api/admin/v1/buyers/" + userId + "/ban",
                "{\"reason\":\"chargeback fraud\",\"version\":" + version + "}");
        assertThat(banned.statusCode()).as(banned.body()).isEqualTo(200);
        assertThat(body(banned).get("status").asString()).isEqualTo("BANNED");
        // 两台设备上已有的会话立即失效
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(laptop.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(401);
        assertThat(laptop.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        // 游客可用的购物车按游客处理，不再是该买家
        assertThat(phone.get("/api/buyer/v1/cart").statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM auth_session WHERE account_type = 'BUYER' AND account_id = ?"
                                + " AND revoked_at IS NULL")
                        .param(Long.parseLong(userId))
                        .query(Long.class)
                        .single())
                .isZero();
        // 不能再登录
        assertThat(tryLogin(new Browser("10.9.3.3"), email)).isEqualTo(403);
        // 重复封禁幂等
        assertThat(admin.post("/api/admin/v1/buyers/" + userId + "/ban", "{\"reason\":\"again\"}")
                        .statusCode())
                .isEqualTo(200);

        JsonNode detail = body(admin.get("/api/admin/v1/buyers/" + userId));
        assertThat(detail.get("buyer").get("status").asString()).isEqualTo("BANNED");
        assertThat(detail.get("history").get(0).get("action").asString()).isEqualTo("user:buyer:ban");
        assertThat(detail.get("history").get(0).get("reason").asString()).isEqualTo("chargeback fraud");
        assertThat(detail.get("history")).hasSize(1);
        assertThat(body(admin.get("/api/admin/v1/system/audit-logs?action=user:buyer:ban"))
                        .get("total")
                        .asLong())
                .isGreaterThanOrEqualTo(1);

        // 解封：可重新登录
        HttpResponse<String> unbanned =
                admin.post("/api/admin/v1/buyers/" + userId + "/unban", "{\"reason\":\"appeal accepted\"}");
        assertThat(unbanned.statusCode()).as(unbanned.body()).isEqualTo(200);
        assertThat(body(unbanned).get("status").asString()).isEqualTo("NORMAL");
        Browser again = new Browser("10.9.3.4");
        assertThat(loginBuyer(again, email)).isEqualTo(userId);
        assertThat(again.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(200);

        // 绕过后台直接改库封禁（E10 的复现方式）：下一次请求复核即吊销会话
        jdbc.sql("UPDATE `user` SET status = 'BANNED' WHERE id = ?")
                .param(Long.parseLong(userId))
                .update();
        assertThat(again.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(401);
        assertThat(again.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        jdbc.sql("UPDATE `user` SET status = 'NORMAL' WHERE id = ?")
                .param(Long.parseLong(userId))
                .update();

        // 权限点：查看 user:read（客服已有），封禁 user:ban 只授客服主管
        assertThat(jdbc.sql("SELECT JSON_CONTAINS(permissions, '\"user:ban\"') FROM admin_role WHERE id = 7")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT JSON_CONTAINS(permissions, '\"user:ban\"') FROM admin_role WHERE id = 4")
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(new Browser("10.9.3.5")
                        .post("/api/admin/v1/buyers/search", "{}")
                        .statusCode())
                .isEqualTo(401);
    }

    int tryLogin(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        if (sent.statusCode() != 200) {
            return sent.statusCode();
        }
        String challengeId = body(sent).get("challengeId").asString();
        String code = match(mail.last(email, "verification code").subject(), "(\\d{6})");
        return b.post(
                        "/api/buyer/v1/auth/otp/verify",
                        "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code
                                + "\"}")
                .statusCode();
    }

    // ---------- HTTP 工具 ----------

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    String loginBuyer(Browser b, String email) {
        try {
            HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
            assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
            String challengeId = body(sent).get("challengeId").asString();
            String code = match(mail.last(email, "verification code").subject(), "(\\d{6})");
            HttpResponse<String> verified = b.post(
                    "/api/buyer/v1/auth/otp/verify",
                    "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
            assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
            return body(verified).get("userId").asString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 一个浏览器：独立 Cookie，自带 XSRF 头；X-Forwarded-For 模拟不同来源 IP。测试客户端从回环地址连接，回环属于默认可信代理网段
     * （shop.security.trusted-proxies），相当于“经网关转发”，因此单值 X-Forwarded-For 即客户端 IP（迭代 4 #120，TrustedProxyFilter）。
     */
    class Browser {
        final String ip;
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        Browser(String ip) {
            this.ip = ip;
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("X-Forwarded-For", ip)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("X-Forwarded-For", ip)
                    .header("X-XSRF-TOKEN", xsrf())
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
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
            return URI.create("http://localhost:" + port + path);
        }
    }

    static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(1);
    }
}
