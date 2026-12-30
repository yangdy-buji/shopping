package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewListQuery;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewSort;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 5 切片 5B 评价端到端（MySQL + Redis + MinIO，真实实现，不用替身；搜索监听因未启动 OpenSearch 不核对）：
 * <ol>
 *   <li>OrderCompleted（实物子单）→ 商品行生成可评价资格（赠品行不生成、虚拟子单不生成、重放不重复）；服务券首次核销与凭证发放生成资格；实付为 0 的行判定为激励；</li>
 *   <li>提交 → 自动审核通过即发布 → 款级汇总与 ReviewPublished；同款再次购买提交 = 更新原评价（历史版本、重新审核）；追评一次；</li>
 *   <li>可疑内容（个人信息）进人工队列、工作台待办计数；人工不通过（原因）/ 通过；同样内容 1 星与 5 星审核结果相同；</li>
 *   <li>带图评价：预签名直传 MinIO（私有，匿名 403）→ 人工通过后转存公开前缀（匿名 200，EXIF 去除）；</li>
 *   <li>公开接口（真实 HTTP）：列表按星级筛选、只看此规格、最有帮助排序、汇总；投票与举报（举报进入队列、不自动隐藏）；商家回复；</li>
 *   <li>邀评：到点按子单发一封（同款已评价用“更新评价”模板）、退出链接令牌免登录生效后不再发；</li>
 *   <li>隐私删除：评价匿名化、图片删除、汇总重算。</li>
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0", "shop.messaging.routes.email=capture"})
@ActiveProfiles({"web", "test"})
class ReviewFlowIntegrationTest {

    static final GenericContainer<?> MINIO = SharedContainers.minio();

    static {
        MINIO.start();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry r) {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> "minio-test");
        r.add("shop.storage.s3.secret-key", () -> "minio-test-secret");
        r.add("shop.storage.s3.bucket", () -> "review-test");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
    }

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
        CapturingEmail capturingEmail() {
            return new CapturingEmail();
        }
    }

    static class CapturingEmail implements ChannelProvider {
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

        List<OutboundMessage> to(String to) {
            return sent.stream().filter(m -> m.to().equals(to)).toList();
        }
    }

    static final AtomicLong IDS = new AtomicLong(8_270_000_000L);

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmail mail;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    CustomerReviewApi reviews;

    @Autowired
    NotificationPreferenceApi preferences;

    @Autowired
    CustomerReviewModerationApi moderation;

    @Autowired
    List<TodoCountApi> todos;

    @Autowired
    ApplicationContext appContext;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient anon = HttpClient.newHttpClient();

    // ---------------------------------------------------------------- 准备数据

    record Family(long familyId, long productA, long productB) {}

    Family family() {
        long fid = IDS.incrementAndGet();
        long a = IDS.incrementAndGet();
        long b = IDS.incrementAndGet();
        jdbc.sql("""
                        INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, created_at, updated_at)
                        VALUES (?, 1, 'Trail Bottle', 'trail-bottle', JSON_ARRAY(), 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").params(fid).update();
        for (long[] p : new long[][] {{a, 1}, {b, 2}}) {
            jdbc.sql("""
                            INSERT INTO product (id, family_id, category_id, product_type, title, variant_attrs, variant_key, slug, status,
                              data_source, created_at, updated_at)
                            VALUES (?, ?, 1, 'GOODS', ?, JSON_ARRAY(JSON_OBJECT('attrId', 1, 'valueId', ?, 'value', ?)), ?, 'trail-bottle',
                              'ACTIVE', 'PLATFORM', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                    .params(
                            p[0],
                            fid,
                            "Trail Bottle " + (p[1] == 1 ? "Blue" : "Red"),
                            p[1],
                            p[1] == 1 ? "Blue" : "Red",
                            "color:" + p[1])
                    .update();
        }
        return new Family(fid, a, b);
    }

    long user() {
        return IDS.incrementAndGet();
    }

    /** 实物子单完成：每个元素 {productId, itemType, payAmount}。返回 itemId 列表。 */
    List<Long> complete(long userId, String orderNo, Object[]... lines) {
        List<OrderLineBrief> briefs = new java.util.ArrayList<>();
        for (Object[] l : lines) {
            briefs.add(new OrderLineBrief(
                    orderNo,
                    IDS.incrementAndGet(),
                    (String) l[1],
                    null,
                    IDS.incrementAndGet(),
                    (Long) l[0],
                    "Trail Bottle",
                    null,
                    Quantity.of("1"),
                    Money.usd((String) l[2]),
                    Money.usd((String) l[2]),
                    Map.of()));
        }
        OrderCompleted e = new OrderCompleted(
                DomainEvent.newEventId(),
                orderNo,
                Instant.now(),
                "P" + orderNo,
                userId,
                1L,
                "AUTO",
                Instant.now(),
                DeliveryBy.PLATFORM,
                Instant.now(),
                briefs,
                "self.vsmall.2c");
        tx.executeWithoutResult(st -> publisher.publishEvent(e));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM review_eligibility WHERE order_no = ?")
                                .param(orderNo)
                                .query(Long.class)
                                .single()
                        >= briefs.stream()
                                .filter(b -> "GOODS".equals(b.itemType()))
                                .count());
        // 同一事件重放不重复生成
        tx.executeWithoutResult(st -> publisher.publishEvent(e));
        return briefs.stream().map(OrderLineBrief::itemId).toList();
    }

    static String orderNo() {
        return "SO" + IDS.incrementAndGet();
    }

    CustomerReviewApi.SubmitResult submit(long userId, long itemId, int rating, String content, List<String> keys) {
        return reviews.submit(
                new CustomerReviewApi.SubmitReviewCommand(userId, itemId, rating, content, keys, "Jonathan Doe"));
    }

    // ---------------------------------------------------------------- 1–3 资格、发布、更新、追评、人工审核

    @Test
    void eligibilitySubmitUpdateFollowUpAndModeration() throws Exception {
        Family f = family();
        long u = user();
        String o1 = orderNo();
        List<Long> items = complete(
                u, o1, new Object[] {f.productA(), "GOODS", "19.99"}, new Object[] {f.productB(), "GIFT", "0.00"});
        long item1 = items.get(0);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM review_eligibility WHERE order_no = ?")
                        .param(o1)
                        .query(Long.class)
                        .single())
                .as("赠品行不生成资格")
                .isEqualTo(1L);
        assertThat(reviews.pendingToReview(u)).singleElement().satisfies(e -> {
            assertThat(e.itemId()).isEqualTo(item1);
            assertThat(e.familyId()).isEqualTo(f.familyId());
            assertThat(e.variantText()).isEqualTo("Blue");
            assertThat(e.reviewedReviewId()).isNull();
        });
        // 他人不能用这一行
        assertThatThrownBy(() -> submit(user(), item1, 5, "Great", List.of()))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "REVIEW_NOT_ELIGIBLE");
        assertThatThrownBy(() -> submit(u, item1, 0, "x", List.of()))
                .hasFieldOrPropertyWithValue("code", "REVIEW_INPUT_INVALID");
        assertThatThrownBy(() -> submit(u, item1, 4, "ok", List.of("product/other.jpg")))
                .hasFieldOrPropertyWithValue("code", "REVIEW_INPUT_INVALID");

        // 干净内容：直接发布
        CustomerReviewApi.SubmitResult r1 = submit(u, item1, 2, "Leaks after a week. Not great.", List.of());
        assertThat(r1.status()).isEqualTo(ReviewStatus.PUBLISHED);
        assertThat(r1.updated()).isFalse();
        CustomerReviewApi.RatingSummary s1 = reviews.summary(f.familyId());
        assertThat(s1.count()).isEqualTo(1);
        assertThat(s1.average()).isEqualByComparingTo("2.0");
        assertThat(s1.starCounts()).containsEntry(2, 1).containsEntry(5, 0);
        // 重复提交同样内容 = 幂等（不产生历史版本）
        assertThat(submit(u, item1, 2, "Leaks after a week. Not great.", List.of())
                        .reviewId())
                .isEqualTo(r1.reviewId());
        assertThat(revisions(r1.reviewId())).isZero();

        // 再次购买同款（另一规格）：提交即更新原评价，旧内容进历史版本
        String o2 = orderNo();
        long item2 =
                complete(u, o2, new Object[] {f.productB(), "GOODS", "21.00"}).get(0);
        assertThat(reviews.pendingToReview(u))
                .anySatisfy(e -> assertThat(e.reviewedReviewId()).isEqualTo(r1.reviewId()));
        CustomerReviewApi.SubmitResult r2 = submit(u, item2, 4, "Second bottle is fine, seal was fixed.", List.of());
        assertThat(r2.reviewId()).isEqualTo(r1.reviewId());
        assertThat(r2.updated()).isTrue();
        assertThat(r2.status()).isEqualTo(ReviewStatus.PUBLISHED);
        assertThat(revisions(r1.reviewId())).isEqualTo(1);
        assertThat(reviews.summary(f.familyId()).average()).isEqualByComparingTo("4.0");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM review WHERE user_id = ? AND family_id = ? AND seq = 0")
                        .params(u, f.familyId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 追评一次
        CustomerReviewApi.SubmitResult fu = reviews.followUp(
                new CustomerReviewApi.FollowUpCommand(u, item2, "Three months later, still no leaks.", List.of()));
        assertThat(fu.status()).isEqualTo(ReviewStatus.PUBLISHED);
        assertThatThrownBy(() -> reviews.followUp(new CustomerReviewApi.FollowUpCommand(u, item2, "again", List.of())))
                .hasFieldOrPropertyWithValue("code", "REVIEW_FOLLOW_UP_NOT_ALLOWED");
        CustomerReviewApi.ReviewView v = reviews.listByFamily(
                        new ReviewListQuery(f.familyId(), null, null, false, ReviewSort.NEWEST), new PageQuery(1, 10))
                .items()
                .getFirst();
        assertThat(v.followUp()).isNotNull();
        assertThat(v.edited()).isTrue();
        assertThat(v.maskedNickname()).isEqualTo("J***n");
        assertThat(v.verifiedPurchase()).isTrue();
        assertThat(v.incentivized()).isFalse();
        assertThat(v.variantText()).isEqualTo("Red");

        // 可疑内容（个人信息）：1 星与 5 星结果相同，都进人工队列；不影响已发布汇总
        Family g = family();
        long u1 = user();
        long u5 = user();
        long i1 = complete(u1, orderNo(), new Object[] {g.productA(), "GOODS", "9.00"})
                .get(0);
        long i5 = complete(u5, orderNo(), new Object[] {g.productA(), "GOODS", "9.00"})
                .get(0);
        String pii = "Call me at 415-555-0134 if you want details.";
        CustomerReviewApi.SubmitResult low = submit(u1, i1, 1, pii, List.of());
        CustomerReviewApi.SubmitResult high = submit(u5, i5, 5, pii, List.of());
        assertThat(low.status()).isEqualTo(ReviewStatus.PENDING);
        assertThat(high.status()).isEqualTo(ReviewStatus.PENDING);
        assertThat(reviews.summary(g.familyId()).count()).isZero();
        assertThat(moderation.queue(new PageQuery(1, 100)).items())
                .filteredOn(t -> t.reviewId() == low.reviewId() || t.reviewId() == high.reviewId())
                .hasSize(2)
                .allSatisfy(t -> assertThat(t.ruleCodes()).containsExactly("PII"));
        assertThat(todo("CUSTOMER_REVIEW_PENDING")).isGreaterThanOrEqualTo(2);

        // 人工：不通过须选原因；一条不通过、一条通过
        assertThatThrownBy(() -> moderation.decide(
                        new CustomerReviewModerationApi.DecideCommand(low.reviewId(), false, null, List.of(), 9L)))
                .hasFieldOrPropertyWithValue("code", "REVIEW_INPUT_INVALID");
        moderation.decide(
                new CustomerReviewModerationApi.DecideCommand(high.reviewId(), false, "PERSONAL_INFO", List.of(), 9L));
        moderation.decide(new CustomerReviewModerationApi.DecideCommand(low.reviewId(), true, null, List.of(), 9L));
        assertThat(reviews.summary(g.familyId()).count()).isEqualTo(1);
        assertThat(reviews.myReviews(u5, new PageQuery(1, 10)).items().getFirst())
                .satisfies(m -> {
                    assertThat(m.status()).isEqualTo(ReviewStatus.REJECTED);
                    assertThat(m.rejectReason()).isEqualTo("PERSONAL_INFO");
                });
        CustomerReviewModerationApi.AdminReviewDetail d = moderation.detail(low.reviewId());
        assertThat(d.moderations())
                .extracting(CustomerReviewModerationApi.ModerationItem::stage)
                .containsExactly("MANUAL", "AUTO");
        assertThat(d.orderNo()).isNotBlank();

        // 激励：实付为 0 的商品行（免费获得）系统判定并标注
        long uf = user();
        long freeItem = complete(uf, orderNo(), new Object[] {g.productB(), "GOODS", "0.00"})
                .get(0);
        submit(uf, freeItem, 5, "Received this for free. Works well.", List.of());
        assertThat(reviews.listByFamily(
                                new ReviewListQuery(g.familyId(), g.productB(), null, false, ReviewSort.NEWEST),
                                new PageQuery(1, 10))
                        .items())
                .singleElement()
                .satisfies(x -> assertThat(x.incentivized()).isTrue());

        // 删除自己的评价：主评连同追评下线，汇总重算
        reviews.delete(u, r1.reviewId());
        assertThat(reviews.summary(f.familyId()).count()).isZero();
        assertThat(jdbc.sql("SELECT status FROM review WHERE parent_id = ?")
                        .param(r1.reviewId())
                        .query(String.class)
                        .single())
                .isEqualTo("DELETED");
    }

    // ---------------------------------------------------------------- 4–5 图片、公开接口、投票、举报、回复

    @Test
    void imagesArePrivateUntilApprovedAndPublicEndpointsFilterAndSort() throws Exception {
        Family f = family();
        long u = user();
        long item = complete(u, orderNo(), new Object[] {f.productA(), "GOODS", "15.00"})
                .get(0);
        byte[] photo = jpegWithExif();
        CustomerReviewApi.MediaUpload up = reviews.createMediaUpload(u, "image/jpeg", photo.length);
        assertThat(up.key()).startsWith("review-upload/" + u + "/rvu_");
        HttpResponse<String> put = anon.send(
                HttpRequest.newBuilder(URI.create(up.uploadUrl()))
                        .header("Content-Type", "image/jpeg")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(photo))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        String base = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/review-test/";
        assertThat(anonGet(base + up.key()).statusCode()).as("私有前缀匿名读").isEqualTo(403);
        // 别人的 key 不能引用
        long other = user();
        long otherItem = complete(other, orderNo(), new Object[] {f.productA(), "GOODS", "15.00"})
                .get(0);
        assertThatThrownBy(() -> submit(other, otherItem, 3, "nice", List.of(up.key())))
                .hasFieldOrPropertyWithValue("code", "REVIEW_INPUT_INVALID");

        CustomerReviewApi.SubmitResult r = submit(u, item, 5, "Holds ice all day. Photo attached.", List.of(up.key()));
        assertThat(r.status()).as("文字通过即发布").isEqualTo(ReviewStatus.PUBLISHED);
        assertThat(publicList(f.familyId(), "withMedia=true").get("total").asLong())
                .as("图片待审核前不算带图")
                .isZero();
        assertThat(moderation.queue(new PageQuery(1, 100)).items()).anySatisfy(t -> {
            assertThat(t.reviewId()).isEqualTo(r.reviewId());
            assertThat(t.pendingMediaCount()).isEqualTo(1);
        });
        moderation.decide(new CustomerReviewModerationApi.DecideCommand(r.reviewId(), true, null, List.of(), 9L));
        CustomerReviewApi.ReviewView v = reviews.listByFamily(
                        new ReviewListQuery(f.familyId(), null, null, true, ReviewSort.NEWEST), new PageQuery(1, 10))
                .items()
                .getFirst();
        String url = v.mediaUrls().getFirst();
        assertThat(url).startsWith(base + "product/review/").endsWith(".jpg");
        HttpResponse<byte[]> pub = anon.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(pub.statusCode()).isEqualTo(200);
        assertThat(new String(pub.body(), StandardCharsets.ISO_8859_1))
                .as("EXIF 已去除")
                .doesNotContain("Exif");
        assertThat(anonGet(base + up.key()).statusCode()).as("私有原件已删除").isIn(403, 404);
        assertThat(reviews.summary(f.familyId()).mediaCount()).isEqualTo(1);

        // 第二条：1 星（另一买家），筛选与排序
        long u2 = user();
        long item2 = complete(u2, orderNo(), new Object[] {f.productB(), "GOODS", "15.00"})
                .get(0);
        CustomerReviewApi.SubmitResult bad = submit(u2, item2, 1, "Cap cracked on day one.", List.of());
        reviews.markHelpful(u, bad.reviewId());
        reviews.markHelpful(u, bad.reviewId());
        assertThatThrownBy(() -> reviews.markHelpful(u2, bad.reviewId()))
                .hasFieldOrPropertyWithValue("code", "REVIEW_OWN_REVIEW");
        JsonNode all = publicList(f.familyId(), "sort=MOST_HELPFUL");
        assertThat(all.get("total").asLong()).isEqualTo(2);
        assertThat(all.get("items").get(0).get("reviewId").asString())
                .as("差评不降权：按有帮助排在前")
                .isEqualTo(String.valueOf(bad.reviewId()));
        assertThat(all.get("items").get(0).get("helpfulCount").asInt()).isEqualTo(1);
        assertThat(publicList(f.familyId(), "star=1").get("total").asLong()).isEqualTo(1);
        assertThat(publicList(f.familyId(), "productId=" + f.productA())
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        JsonNode summary = json.readTree(anonGet("http://localhost:" + port + "/api/buyer/v1/product-families/"
                        + f.familyId() + "/rating-summary")
                .body());
        assertThat(summary.get("count").asInt()).isEqualTo(2);
        assertThat(summary.get("average").decimalValue()).isEqualByComparingTo("3.0");
        assertThat(summary.get("starCounts").get("1").asInt()).isEqualTo(1);

        // 举报：进入队列但不自动隐藏；驳回举报后仍展示
        reviews.report(u, bad.reviewId(), CustomerReviewApi.ReportReason.OFFENSIVE);
        assertThat(publicList(f.familyId(), "").get("total").asLong()).isEqualTo(2);
        assertThat(moderation.queue(new PageQuery(1, 100)).items())
                .anySatisfy(t -> assertThat(t.reportCount()).isEqualTo(1));
        moderation.decide(new CustomerReviewModerationApi.DecideCommand(bad.reviewId(), true, null, List.of(), 9L));
        assertThat(moderation.detail(bad.reviewId()).reports())
                .singleElement()
                .satisfies(x -> assertThat(x.status()).isEqualTo("DISMISSED"));

        // 商家回复：只能回复本商家已发布的主评
        moderation.reply(1L, bad.reviewId(), "Sorry about that, please contact support for a replacement.", 9L);
        assertThatThrownBy(() -> moderation.reply(2L, bad.reviewId(), "x", 9L))
                .hasFieldOrPropertyWithValue("code", "REVIEW_NOT_FOUND");
        assertThat(publicList(f.familyId(), "star=1")
                        .get("items")
                        .get(0)
                        .get("sellerReply")
                        .asString())
                .startsWith("Sorry");

        // 隐私删除：匿名化、图片删除、汇总重算
        int n = moderation.deleteForPrivacy(u);
        assertThat(n).isPositive();
        assertThat(jdbc.sql("SELECT CONCAT(status, ':', content, ':', author_name) FROM review WHERE id = ?")
                        .param(r.reviewId())
                        .query(String.class)
                        .single())
                .isEqualTo("DELETED::");
        assertThat(anonGet(url).statusCode()).as("公开图片已删除").isIn(403, 404);
        assertThat(reviews.summary(f.familyId()).count()).isEqualTo(1);
        assertThat(reviews.summary(f.familyId()).mediaCount()).isZero();
        assertThat(jdbc.sql("SELECT helpful_count FROM review WHERE id = ?")
                        .param(bad.reviewId())
                        .query(Integer.class)
                        .single())
                .as("投票随隐私删除撤回")
                .isZero();
    }

    // ---------------------------------------------------------------- 虚拟商品的资格

    @Test
    void voucherFirstRedemptionAndCredentialIssueOpenEligibility() {
        Family f = family();
        long u = user();
        long voucherItem = IDS.incrementAndGet();
        String voucherOrder = orderNo();
        // 发券不生成资格（等首次核销）
        tx.executeWithoutResult(st -> publisher.publishEvent(new FulfillmentSucceeded(
                DomainEvent.newEventId(),
                voucherOrder,
                Instant.now(),
                "F1",
                voucherOrder,
                "P1",
                u,
                1L,
                1,
                FulfillmentType.VOUCHER,
                Instant.now(),
                1,
                null,
                List.of(new FulfillmentSucceeded.Line(voucherItem, 5L, f.productA(), "Spa", Money.usd("20.00"))),
                "self.vsmall.2c")));
        // 非首次核销不生成
        redeem(voucherOrder, voucherItem, u, f.productA(), false);
        // 首次核销生成；同一行第二张券的首次核销不重复
        redeem(voucherOrder, voucherItem, u, f.productA(), true);
        redeem(voucherOrder, voucherItem, u, f.productA(), true);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(reviews.pendingToReview(u))
                        .singleElement()
                        .satisfies(e -> assertThat(e.itemId()).isEqualTo(voucherItem)));
        assertThat(eligibilitySource(voucherItem)).isEqualTo("VOUCHER_FIRST_REDEEMED");
        CustomerReviewApi.SubmitResult r = submit(u, voucherItem, 5, "Great massage.", List.of());
        assertThat(r.status()).isEqualTo(ReviewStatus.PUBLISHED);

        // 凭证发放即可评；实付为 0 判定为激励
        Family g = family();
        long u2 = user();
        long credItem = IDS.incrementAndGet();
        String credOrder = orderNo();
        tx.executeWithoutResult(st -> publisher.publishEvent(new FulfillmentSucceeded(
                DomainEvent.newEventId(),
                credOrder,
                Instant.now(),
                "F2",
                credOrder,
                "P2",
                u2,
                1L,
                1,
                FulfillmentType.CREDENTIAL,
                Instant.now(),
                1,
                null,
                List.of(new FulfillmentSucceeded.Line(credItem, 6L, g.productA(), "Course", Money.usd("0.00"))),
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(reviews.pendingToReview(u2)).hasSize(1));
        assertThat(eligibilitySource(credItem)).isEqualTo("CREDENTIAL_ISSUED");
        submit(u2, credItem, 4, "Useful course.", List.of());
        assertThat(reviews.listByFamily(
                                new ReviewListQuery(g.familyId(), null, null, false, ReviewSort.NEWEST),
                                new PageQuery(1, 10))
                        .items())
                .singleElement()
                .satisfies(x -> assertThat(x.incentivized()).isTrue());
    }

    void redeem(String order, long item, long user, long product, boolean first) {
        tx.executeWithoutResult(st -> publisher.publishEvent(new VoucherRedeemed(
                DomainEvent.newEventId(),
                "RD" + IDS.incrementAndGet(),
                Instant.now(),
                "V1",
                order,
                item,
                user,
                1L,
                "RD1",
                1,
                0,
                1L,
                first,
                5L,
                product,
                "Spa",
                Money.usd("20.00"),
                "voucher.self.vsmall.2c")));
    }

    String eligibilitySource(long itemId) {
        return jdbc.sql("SELECT source_event FROM review_eligibility WHERE item_id = ?")
                .param(itemId)
                .query(String.class)
                .single();
    }

    // ---------------------------------------------------------------- 买家接口（真实 HTTP + 登录会话 + CSRF）

    /** 买家头像（cn-#160）：签发 → 直传 → 保存 → 匿名可读且去 EXIF → 读回一致 → 清空后文件删除。 */
    @Test
    void buyerAvatarOverHttp() throws Exception {
        String profile = "/api/buyer/v1/account/profile";
        String uploads = "/api/buyer/v1/account/avatar-uploads";
        assertThat(new Browser()
                        .send("POST", uploads, "{\"contentType\":\"image/jpeg\",\"contentLength\":10}")
                        .statusCode())
                .isEqualTo(401);
        Browser b = new Browser();
        login(b, "avatar." + IDS.incrementAndGet() + "@example.test");
        assertThat(json.readTree(b.send("GET", profile, null).body())
                        .get("avatarUrl")
                        .asString())
                .isEmpty();
        assertThat(b.send("POST", uploads, "{\"contentType\":\"image/gif\",\"contentLength\":10}")
                        .statusCode())
                .isEqualTo(415);
        assertThat(b.send("POST", uploads, "{\"contentType\":\"image/png\",\"contentLength\":2097153}")
                        .statusCode())
                .isEqualTo(413);

        byte[] photo = jpegWithExif();
        HttpResponse<String> issued =
                b.send("POST", uploads, "{\"contentType\":\"image/jpeg\",\"contentLength\":" + photo.length + "}");
        assertThat(issued.statusCode()).as(issued.body()).isEqualTo(200);
        JsonNode up = json.readTree(issued.body());
        HttpResponse<String> put = anon.send(
                HttpRequest.newBuilder(URI.create(up.get("uploadUrl").asString()))
                        .header("Content-Type", "image/jpeg")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(photo))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).isEqualTo(200);

        HttpResponse<String> saved =
                b.send("PUT", profile, "{\"avatarUrl\":\"" + up.get("key").asString() + "\"}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        String url = json.readTree(saved.body()).get("avatarUrl").asString();
        HttpRequest open = HttpRequest.newBuilder(URI.create(url)).build();
        HttpResponse<byte[]> image = anon.send(open, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(new String(image.body(), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("Exif");

        // 只改昵称的旧客户端不影响头像
        assertThat(b.send("PUT", profile, "{\"nickname\":\"Ann\"}").statusCode())
                .isEqualTo(200);
        assertThat(json.readTree(b.send("GET", profile, null).body())
                        .get("avatarUrl")
                        .asString())
                .isEqualTo(url);
        assertThat(b.send("PUT", profile, "{\"avatarUrl\":\"https://example.com/a.png\"}")
                        .statusCode())
                .isEqualTo(400);

        HttpResponse<String> cleared = b.send("PUT", profile, "{\"avatarUrl\":null}");
        assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
        assertThat(json.readTree(cleared.body()).get("avatarUrl").asString()).isEmpty();
        assertThat(json.readTree(cleared.body()).get("nickname").asString()).isEqualTo("Ann");
        assertThat(anon.send(open, HttpResponse.BodyHandlers.discarding()).statusCode())
                .isIn(403, 404);
    }

    @Test
    void buyerEndpointsOverHttp() throws Exception {
        Family f = family();
        Browser guest = new Browser();
        assertThat(guest.send("GET", "/api/buyer/v1/reviews/pending", null).statusCode())
                .as("游客访问待评价")
                .isEqualTo(401);
        Browser b = new Browser();
        String email = "reviewer." + IDS.incrementAndGet() + "@example.test";
        long uid = login(b, email);
        String order = orderNo();
        complete(uid, order, new Object[] {f.productA(), "GOODS", "12.00"});

        JsonNode pending = json.readTree(
                b.send("GET", "/api/buyer/v1/reviews/pending", null).body());
        assertThat(pending.get(0).get("orderNo").asString()).isEqualTo(order);
        String itemId = pending.get(0).get("itemId").asString();

        byte[] photo = jpegWithExif();
        HttpResponse<String> issued = b.send(
                "POST",
                "/api/buyer/v1/reviews/media-uploads",
                "{\"contentType\":\"image/jpeg\",\"contentLength\":" + photo.length + "}");
        assertThat(issued.statusCode()).as(issued.body()).isEqualTo(200);
        JsonNode up = json.readTree(issued.body());
        HttpResponse<String> put = anon.send(
                HttpRequest.newBuilder(URI.create(up.get("uploadUrl").asString()))
                        .header("Content-Type", "image/jpeg")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(photo))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).isEqualTo(200);

        HttpResponse<String> submitted = b.send(
                "POST",
                "/api/buyer/v1/reviews",
                "{\"itemId\":\"" + itemId + "\",\"rating\":2,\"content\":\"Too heavy for hiking.\",\"imageKeys\":[\""
                        + up.get("key").asString() + "\"]}");
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        String reviewId = json.readTree(submitted.body()).get("reviewId").asString();
        assertThat(json.readTree(submitted.body()).get("status").asString()).isEqualTo("PUBLISHED");
        long published = publishedEvents(reviewId);
        assertThat(published).isPositive();

        JsonNode mine =
                json.readTree(b.send("GET", "/api/buyer/v1/reviews/mine", null).body());
        assertThat(mine.get("items").get(0).get("images").get(0).get("status").asString())
                .isEqualTo("PENDING");
        assertThat(mine.get("items").get(0).get("images").get(0).get("url").asString())
                .contains("X-Amz-Signature");

        // 已发布 → 已发布的修改也发 ReviewPublished（搜索按款重建评分）
        HttpResponse<String> edited = b.send(
                "POST",
                "/api/buyer/v1/reviews",
                "{\"itemId\":\"" + itemId
                        + "\",\"rating\":4,\"content\":\"Heavy, but it never leaks.\",\"imageKeys\":[\""
                        + up.get("key").asString() + "\"]}");
        assertThat(json.readTree(edited.body()).get("updated").asBoolean()).isTrue();
        assertThat(publishedEvents(reviewId)).isGreaterThan(published);
        assertThat(reviews.summary(f.familyId()).average()).isEqualByComparingTo("4.0");

        // 非法 id 400；自己的评价不能投票
        assertThat(b.send("POST", "/api/buyer/v1/reviews/abc/helpful", "{}").statusCode())
                .isEqualTo(400);
        assertThat(b.send("POST", "/api/buyer/v1/reviews/" + reviewId + "/helpful", "{}")
                        .statusCode())
                .isEqualTo(422);
        assertThat(b.send("GET", "/api/buyer/v1/reviews/invitations", null).body())
                .contains("\"optedOut\":false");

        assertThat(b.send("DELETE", "/api/buyer/v1/reviews/" + reviewId, null).statusCode())
                .isEqualTo(204);
        assertThat(reviews.summary(f.familyId()).count()).isZero();
        assertThat(json.readTree(guest.send("GET", "/api/buyer/v1/product-families/" + f.familyId() + "/reviews", null)
                                .body())
                        .get("total")
                        .asLong())
                .isZero();
    }

    long publishedEvents(String reviewId) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE event_type LIKE '%ReviewPublished' AND serialized_event LIKE ?")
                .param("%\"reviewId\":" + reviewId + ",%")
                .query(Long.class)
                .single();
    }

    long login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.send("POST", "/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = json.readTree(sent.body()).get("challengeId").asString();
        String code = PrivacyRightsIntegrationTest.match(
                AccountFlowIntegrationTest.lastMail(mail.sent, email, "verification code")
                        .subject(),
                "(\\d{6})");
        HttpResponse<String> verified = b.send(
                "POST",
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return Long.parseLong(json.readTree(verified.body()).get("userId").asString());
    }

    // ---------------------------------------------------------------- 6 邀评

    @Test
    void invitationIsSentOncePerOrderAndRespectsOptOut() throws Exception {
        Family f = family();
        long u = buyerWithEmail("invitee");
        String email = "invitee." + u + "@example.test";
        String o = orderNo();
        complete(u, o, new Object[] {f.productA(), "GOODS", "10.00"}, new Object[] {f.productB(), "GOODS", "10.00"});
        Object service = bean("com.yuanyuan.product.application.review.ReviewInvitationService");
        // 未到邀请时点：不发
        call(service, "inviteDue");
        assertThat(mail.to(email)).isEmpty();
        backdate(o, 4);
        call(service, "inviteDue");
        await().atMost(Duration.ofSeconds(10)).until(() -> mail.to(email).size() == 1);
        OutboundMessage m = mail.to(email).getFirst();
        assertThat(m.subject()).contains(o);
        assertThat(m.textBody()).contains("Trail Bottle").contains("/reviews/opt-out?token=");
        assertThat(m.headers().get("List-Unsubscribe")).contains("/api/buyer/v1/notifications/unsubscribe?token=");
        call(service, "inviteDue");
        Thread.sleep(500);
        assertThat(mail.to(email)).as("每单一封").hasSize(1);

        // 同款已评价：下一单用“更新评价”模板
        long item = jdbc.sql("SELECT item_id FROM review_eligibility WHERE order_no = ? ORDER BY item_id LIMIT 1")
                .param(o)
                .query(Long.class)
                .single();
        submit(u, item, 4, "Good bottle.", List.of());
        String o2 = orderNo();
        complete(u, o2, new Object[] {f.productA(), "GOODS", "10.00"});
        backdate(o2, 4);
        call(service, "inviteDue");
        await().atMost(Duration.ofSeconds(10)).until(() -> mail.to(email).size() == 2);
        assertThat(mail.to(email).get(1).subject()).startsWith("Revise your review");

        // 退出链接（免登录，真实 HTTP + CSRF）：之后不再发
        String token = java.net.URLDecoder.decode(
                PrivacyRightsIntegrationTest.match(mail.to(email).get(1).textBody(), "token=([^\\s]+)"),
                StandardCharsets.UTF_8);
        Browser b = new Browser();
        assertThat(b.post("/api/buyer/v1/reviews/invitations/opt-out-by-token", "{\"token\":\"bad.token\"}")
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> ok =
                b.post("/api/buyer/v1/reviews/invitations/opt-out-by-token", "{\"token\":\"" + token + "\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(preferences.isOptedIn(u, PreferenceKey.REVIEW_INVITATION_EMAIL))
                .isFalse();
        String o3 = orderNo();
        complete(u, o3, new Object[] {f.productB(), "GOODS", "10.00"});
        backdate(o3, 4);
        call(service, "inviteDue");
        Thread.sleep(500);
        assertThat(mail.to(email)).hasSize(2);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM review_eligibility WHERE order_no = ? AND invited_at IS NOT NULL")
                        .param(o3)
                        .query(Long.class)
                        .single())
                .as("退出后只标记、不发送")
                .isEqualTo(1L);

        // 资格到期
        jdbc.sql("UPDATE review_eligibility SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE order_no = ?")
                .param(o3)
                .update();
        long expiredItem = jdbc.sql("SELECT item_id FROM review_eligibility WHERE order_no = ?")
                .param(o3)
                .query(Long.class)
                .single();
        assertThatThrownBy(() -> submit(u, expiredItem, 3, "late", List.of()))
                .hasFieldOrPropertyWithValue("code", "REVIEW_ELIGIBILITY_EXPIRED");
        call(service, "expire");
        assertThat(jdbc.sql("SELECT status FROM review_eligibility WHERE order_no = ?")
                        .param(o3)
                        .query(String.class)
                        .single())
                .isEqualTo("EXPIRED");
    }

    // ---------------------------------------------------------------- 工具

    long buyerWithEmail(String prefix) {
        long id = user();
        jdbc.sql("""
                        INSERT INTO `user` (id, email, nickname, register_source, created_at, updated_at)
                        VALUES (?, ?, 'Invitee', 'OTP', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").params(id, prefix + "." + id + "@example.test").update();
        return id;
    }

    void backdate(String orderNo, int days) {
        jdbc.sql("UPDATE review_eligibility SET eligible_from = UTC_TIMESTAMP(3) - INTERVAL ? DAY WHERE order_no = ?")
                .params(days, orderNo)
                .update();
    }

    long revisions(long reviewId) {
        return jdbc.sql("SELECT COUNT(*) FROM review_revision WHERE review_id = ?")
                .param(reviewId)
                .query(Long.class)
                .single();
    }

    long todo(String type) {
        for (TodoCountApi t : todos) {
            if (t.types().contains(type)) {
                return t.countTodo(TodoScope.values()[0], null, List.of(type)).getOrDefault(type, 0L);
            }
        }
        throw new AssertionError("no todo source for " + type);
    }

    JsonNode publicList(long familyId, String query) throws Exception {
        HttpResponse<String> r = anonGet(
                "http://localhost:" + port + "/api/buyer/v1/product-families/" + familyId + "/reviews?" + query);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    HttpResponse<String> anonGet(String url) throws Exception {
        return anon.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    Object bean(String className) throws Exception {
        return appContext.getBean(Class.forName(className));
    }

    static Object call(Object target, String method) throws Exception {
        java.lang.reflect.Method m = target.getClass().getDeclaredMethod(method);
        m.setAccessible(true);
        return m.invoke(target);
    }

    /** 带 EXIF（APP1 段，含 GPS 字样）的 JPEG。 */
    static byte[] jpegWithExif() throws Exception {
        BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.CYAN);
        g.fillRect(0, 0, 64, 48);
        g.dispose();
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            w.setOutput(ios);
            IIOMetadata meta =
                    w.getDefaultImageMetadata(javax.imageio.ImageTypeSpecifier.createFromRenderedImage(img), null);
            w.write(new IIOImage(img, null, meta));
        }
        byte[] plain = out.toByteArray();
        // 在 SOI 之后插入 APP1 Exif 段
        byte[] payload = "Exif\0\0GPSLatitude=37.7749".getBytes(StandardCharsets.ISO_8859_1);
        int len = payload.length + 2;
        ByteArrayOutputStream withExif = new ByteArrayOutputStream();
        withExif.write(plain, 0, 2);
        withExif.write(new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) (len >> 8), (byte) len});
        withExif.write(payload);
        withExif.write(plain, 2, plain.length - 2);
        return withExif.toByteArray();
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (!"GET".equals(method) && xsrf() == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder r = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh) Chrome/130.0")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (!"GET".equals(method)) {
                r.header("X-XSRF-TOKEN", xsrf());
            }
            return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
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
}
