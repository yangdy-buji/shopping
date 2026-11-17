package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.event.TransientLockRetryInterceptor;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.trade.OrderAddressChanged;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderPaid;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 集成测试（Testcontainers：MySQL 8 + Redis + OpenSearch）：Flyway 从空库执行、应用启动、健康检查、
 * 事件发布登记与业务同事务落库并在提交后被监听器处理、监听器按 eventId 幂等、sys_config 与 feature_flag 读取。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class AppIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        /** 健康检查断言整体 UP，含 opensearch 指示器。 */
        @Bean
        static org.springframework.test.context.DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }

        @Bean
        ProbeListener probeListener(ConsumedEventGuard guard) {
            return new ProbeListener(guard);
        }
    }

    record ProbeEvent(String eventId, String bizNo, Instant occurredAt) implements DomainEvent {}

    static class ProbeListener {
        private final AtomicInteger handled = new AtomicInteger();
        private final ConsumedEventGuard guard;

        ProbeListener(ConsumedEventGuard guard) {
            this.guard = guard;
        }

        /** 监听器 bean 被代理（异步 + 事务），测试经方法而不是字段读取计数。 */
        public int handledCount() {
            return handled.get();
        }

        @ApplicationModuleListener
        void on(ProbeEvent event) {
            if (guard.firstTime(event.eventId(), "test.probe")) {
                handled.incrementAndGet();
            }
        }
    }

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    EventSerializer eventSerializer;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ProbeListener listener;

    @Autowired
    ConsumedEventGuard guard;

    @Autowired
    SysConfig sysConfig;

    @Autowired
    FeatureFlags featureFlags;

    @Autowired
    IdGenerator idGenerator;

    @Autowired
    SqlSessionFactory sqlSessionFactory;

    @LocalManagementPort
    int managementPort;

    @LocalServerPort
    int serverPort;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping handlerMapping;

    /** 模块事件监听的死锁重试拦截器排在事务拦截器之前（每次重试一个新事务，迭代 4 变更 #12）。 */
    @Test
    void moduleListenersRetryLockFailuresOutsideTheTransaction() {
        assertThat(listener).isInstanceOf(Advised.class);
        List<Object> advices = Arrays.stream(((Advised) listener).getAdvisors())
                .<Object>map(Advisor::getAdvice)
                .toList();
        int retry = indexOf(advices, TransientLockRetryInterceptor.class);
        int txIdx = indexOf(advices, TransactionInterceptor.class);
        assertThat(retry).as("retry advisor present").isNotNegative();
        assertThat(txIdx).as("transaction advisor present").isGreaterThan(retry);
    }

    private static int indexOf(List<Object> advices, Class<?> type) {
        for (int i = 0; i < advices.size(); i++) {
            if (type.isInstance(advices.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 契约检查第一步：已提交的 OpenAPI 文档（frontend/api-client/openapi）必须与代码一致；
     * 第二步由 CI 用 oasdiff 与基线分支比对破坏性变更（API 与鉴权规范 §6）。
     */
    @Test
    void committedOpenApiSpecsAreUpToDate() throws Exception {
        JsonMapper json = JsonMapper.builder().build();
        // open 是对外契约（v1 只做向后兼容变更，API 与鉴权规范 §6），同样提交并比对
        for (String group : new String[] {"buyer", "admin", "open"}) {
            JsonNode actual = json.readTree(RestClient.create()
                    .get()
                    .uri("http://localhost:" + serverPort + "/v3/api-docs/" + group)
                    .retrieve()
                    .body(String.class));
            ((ObjectNode) actual).remove("servers");
            Path file = Path.of("..", "frontend", "api-client", "openapi", group + ".json");
            String rendered = renderLikeJsonStringify(actual, "") + "\n";
            if (Boolean.getBoolean("openapi.write")) {
                // 生成模式：./mvnw -pl app verify -Dtest=AppIntegrationTest -Dopenapi.write=true（在 Testcontainers 中启动，不连共享库）
                Files.writeString(file, rendered);
                continue;
            }
            // 比对文本而不是 JsonNode：ObjectNode.equals 不看键顺序，键序或格式漂移只会变成提交时的噪声 diff（变更 iteration-5 #281）
            assertThat(Files.readString(file))
                    .as(
                            "OpenAPI '%s' changed: run ./mvnw -pl app verify -Dtest=AppIntegrationTest -Dopenapi.write=true, then npm run api:types in frontend/",
                            group)
                    .isEqualTo(rendered);
        }
    }

    /**
     * 与 frontend/api-client/scripts/generate.mjs 的 JSON.stringify(spec, null, 2) 逐字节相同：两条生成路径写出同一个文件，
     * 只跑其中一条不再产生数万行格式 diff（变更 iteration-5 #281）。
     */
    static String renderLikeJsonStringify(JsonNode node, String indent) {
        String inner = indent + "  ";
        if (node.isObject()) {
            if (node.isEmpty()) {
                return "{}";
            }
            List<String> parts = new ArrayList<>();
            node.properties()
                    .forEach(e -> parts.add(inner + new tools.jackson.databind.node.StringNode(e.getKey()) + ": "
                            + renderLikeJsonStringify(e.getValue(), inner)));
            return "{\n" + String.join(",\n", parts) + "\n" + indent + "}";
        }
        if (node.isArray()) {
            if (node.isEmpty()) {
                return "[]";
            }
            List<String> parts = new ArrayList<>();
            node.forEach(v -> parts.add(inner + renderLikeJsonStringify(v, inner)));
            return "[\n" + String.join(",\n", parts) + "\n" + indent + "]";
        }
        return node.toString();
    }

    /**
     * springdoc 按 schema 名去重：同一分组内两个不同的类同名时后者静默覆盖前者（曾发生两个 ReportRequest 互相覆盖，变更 iteration-5 #188）。
     * 跨分组同名互不影响（各分组各自一份文档）。修复方式：改类名或 @Schema(name = …)。
     */
    @Test
    void openApiSchemaNamesAreUniqueWithinEachGroup() {
        for (String prefix : new String[] {"/api/buyer/v1/", "/api/admin/v1/", "/open/"}) {
            OpenApiSchemaNames names = new OpenApiSchemaNames();
            handlerMapping.getHandlerMethods().forEach((info, method) -> {
                if (info.getPatternValues().stream().noneMatch(p -> p.startsWith(prefix))) {
                    return;
                }
                names.add(method.getMethod().getGenericReturnType());
                for (java.lang.reflect.Parameter p : method.getMethod().getParameters()) {
                    if (p.isAnnotationPresent(org.springframework.web.bind.annotation.RequestBody.class)) {
                        names.add(p.getParameterizedType());
                    }
                }
            });
            assertThat(names.size()).as("%s 下应收集到接口 DTO", prefix).isPositive();
            assertThat(names.duplicates())
                    .as("%s 下同名 DTO（springdoc 只保留其一）", prefix)
                    .isEmpty();
        }
    }

    /** 收集器本身：同名的两个嵌套 record 必须被拦下，含 record 组件泛型里的类型；@Schema(name) 改名后放行。 */
    @Test
    void schemaNameCollectorDetectsDuplicates() {
        OpenApiSchemaNames names = new OpenApiSchemaNames();
        names.add(SchemaProbeA.Wrapper.class);
        names.add(SchemaProbeB.Payload.class);
        assertThat(names.duplicates()).containsOnlyKeys("Payload");
        OpenApiSchemaNames renamed = new OpenApiSchemaNames();
        renamed.add(SchemaProbeA.Payload.class);
        renamed.add(SchemaProbeC.Payload.class);
        assertThat(renamed.duplicates()).isEmpty();
    }

    static class SchemaProbeA {
        record Payload(String a) {}

        record Wrapper(List<Payload> items) {}
    }

    static class SchemaProbeB {
        record Payload(String b) {}
    }

    static class SchemaProbeC {
        @io.swagger.v3.oas.annotations.media.Schema(name = "RenamedPayload")
        record Payload(String c) {}
    }

    /** 事件字段改为枚举（变更 iteration-4 #212）后，event_publication 里按字符串存的旧 JSON 仍能反序列化。 */
    @Test
    void eventsStoredWithStringFulfillmentFieldsStillDeserialize() {
        String shipped = """
                {"eventId":"e1","bizNo":"S1","occurredAt":"2026-11-01T00:00:00Z","orderNo":"S1","parentOrderNo":"P1",\
                "buyerId":1,"sellerId":1,"deliveryNos":["D1"],"shippedAt":"2026-11-01T00:00:00Z","allShipped":true,\
                "deliveryBy":"SELLER"}""";
        OrderShipped e = eventSerializer.deserialize(shipped, OrderShipped.class);
        assertThat(e.deliveryBy()).isEqualTo(DeliveryBy.SELLER);
        OrderShipped legacy = eventSerializer.deserialize(shipped.replace("\"SELLER\"", "null"), OrderShipped.class);
        assertThat(legacy.deliveryBy()).isNull();

        String changed = """
                {"eventId":"e2","bizNo":"9","occurredAt":"2026-11-01T00:00:00Z","offerId":9,"productId":8,"sellerId":1,\
                "changeType":"CREATED","productType":"GOODS","fulfillmentType":"PHYSICAL","giftOnly":false,\
                "changedFields":[],"version":1}""";
        assertThat(eventSerializer.deserialize(changed, OfferChanged.class).fulfillmentType())
                .isEqualTo(FulfillmentType.PHYSICAL);

        assertThat(eventSerializer.serialize(e).toString()).contains("\"deliveryBy\":\"SELLER\"");
    }

    /**
     * 交易事件加 bizCode（平台 SPI 计划 A3，变更 platform-spi #12）后，A3 之前登记、尚未投递的事件仍能消费：夹具是 dev 库
     * EVENT_PUBLICATION 里改动前的真实 serialized_event（不含 bizCode），经 Modulith 实际使用的 EventSerializer 反序列化为空串、不抛异常；
     * 新格式往返保留 bizCode（Jackson 仍选规范构造器，而不是保留的旧签名构造器）。
     */
    @Test
    void tradeEventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        List<Class<? extends DomainEvent>> types = List.of(
                OrderCreated.class,
                OrderPaid.class,
                OrderClosed.class,
                OrderCompleted.class,
                OrderCancelRequested.class,
                OrderAddressChanged.class);
        for (Class<? extends DomainEvent> type : types) {
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + type.getSimpleName() + ".json")) {
                assertThat(in).as(type.getSimpleName()).isNotNull();
                json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            assertThat(json).doesNotContain("bizCode");
            DomainEvent legacy = eventSerializer.deserialize(json, type);
            assertThat(legacy.eventId()).as(type.getSimpleName()).isNotBlank();
            assertThat(bizCodeOf(legacy)).as(type.getSimpleName()).isEmpty();

            DomainEvent tagged = eventSerializer.deserialize(
                    json.substring(0, json.length() - 1) + ",\"bizCode\":\"self.vsmall.2c\"}", type);
            assertThat(bizCodeOf(tagged)).as(type.getSimpleName()).isEqualTo("self.vsmall.2c");
            DomainEvent roundTrip = eventSerializer.deserialize(
                    eventSerializer.serialize(tagged).toString(), type);
            assertThat(roundTrip).as(type.getSimpleName()).isEqualTo(tagged);
        }
        OrderPaid paid = eventSerializer.deserialize(
                new String(
                        getClass()
                                .getResourceAsStream("/events/pre-biz-code/OrderPaid.json")
                                .readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8),
                OrderPaid.class);
        assertThat(paid.payAmount()).isNotNull();
        assertThat(paid.lines()).isNotEmpty();
    }

    private static String bizCodeOf(DomainEvent e) {
        return switch (e) {
            case OrderCreated x -> x.bizCode();
            case OrderPaid x -> x.bizCode();
            case OrderClosed x -> x.bizCode();
            case OrderCompleted x -> x.bizCode();
            case OrderCancelRequested x -> x.bizCode();
            case OrderAddressChanged x -> x.bizCode();
            default -> throw new IllegalArgumentException(e.getClass().getName());
        };
    }

    @Test
    void healthEndpointIsUp() {
        String body = RestClient.create()
                .get()
                .uri("http://localhost:" + managementPort + "/actuator/health")
                .retrieve()
                .body(String.class);
        assertThat(body).contains("\"status\":\"UP\"");
    }

    @Test
    void flywayCreatedInfraTables() {
        for (String table : new String[] {
            "EVENT_PUBLICATION", "consumed_event", "shedlock", "id_worker_lease", "sys_config", "feature_flag"
        }) {
            Integer n = jdbc.sql(
                            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?")
                    .param(table)
                    .query(Integer.class)
                    .single();
            assertThat(n).as(table).isEqualTo(1);
        }
    }

    @Test
    void eventIsRegisteredInTransactionAndHandledOnceAfterCommit() {
        ProbeEvent event = new ProbeEvent(DomainEvent.newEventId(), "P0001", Instant.now());
        int before = listener.handledCount();
        tx.executeWithoutResult(s -> publisher.publishEvent(event));

        await().atMost(Duration.ofSeconds(10)).until(() -> listener.handledCount() == before + 1);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql(
                                        "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE serialized_event LIKE ? AND completion_date IS NOT NULL")
                                .param("%" + event.eventId() + "%")
                                .query(Integer.class)
                                .single()
                        == 1);

        // 补投同一事件时，监听器按 eventId 去重，不重复处理
        Boolean first = tx.execute(s -> guard.firstTime(event.eventId(), "test.probe"));
        assertThat(first).isFalse();
        assertThat(listener.handledCount()).isEqualTo(before + 1);
    }

    @Test
    void readsSysConfigAndFeatureFlags() {
        jdbc.sql("INSERT INTO sys_config (config_key, config_value, value_type, created_at, updated_at) "
                        + "VALUES ('test.timeout', '15m', 'DURATION', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        jdbc.sql("INSERT INTO feature_flag (flag_key, enabled, rules, created_at, updated_at) "
                        + "VALUES ('test.flag', 1, '{\"envs\":[\"local\"]}', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        ((com.yuanyuan.config.application.DbSysConfig) sysConfig).invalidate();
        ((com.yuanyuan.config.application.DbFeatureFlags) featureFlags).invalidate();

        assertThat(sysConfig.getDuration("test.timeout", Duration.ZERO)).isEqualTo(Duration.ofMinutes(15));
        assertThat(featureFlags.isOn("test.flag")).isTrue();
        assertThat(featureFlags.isOn("missing.flag")).isFalse();
    }

    /** MyBatis-Plus 的 ASSIGN_ID 与注入的 IdGenerator 是同一个租约生成器，且已持有 worker id。 */
    @Test
    void mybatisPlusUsesTheLeasedIdGenerator() {
        GlobalConfig global = GlobalConfigUtils.getGlobalConfig(sqlSessionFactory.getConfiguration());
        assertThat(global.getIdentifierGenerator()).isSameAs(idGenerator);
        assertThat(idGenerator.nextId()).isPositive();
        Integer held = jdbc.sql("SELECT COUNT(*) FROM id_worker_lease WHERE lease_until > UTC_TIMESTAMP(3)")
                .query(Integer.class)
                .single();
        assertThat(held).isEqualTo(1);
    }
}
