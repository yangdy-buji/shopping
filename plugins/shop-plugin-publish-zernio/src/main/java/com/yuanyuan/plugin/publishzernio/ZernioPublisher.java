package com.yuanyuan.plugin.publishzernio;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.CostModel;
import com.yuanyuan.spi.publish.DailyCap;
import com.yuanyuan.spi.publish.ExternalPostRef;
import com.yuanyuan.spi.publish.MediaItem;
import com.yuanyuan.spi.publish.MetricsPort;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PlatformProfile;
import com.yuanyuan.spi.publish.PostFormat;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishCapability;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishReasons;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.publish.PublishStatus;
import com.yuanyuan.spi.publish.PublisherProfile;
import com.yuanyuan.spi.publish.PublisherProvider;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Zernio（原 Late）发布提供方（平台 SPI 计划 G3，code {@value #CODE}；用户决定 G3-2：备用）。REST {@code https://zernio.com/api/v1}，
 * {@code Authorization: Bearer <apiKey>}。
 *
 * <ul>
 *   <li>{@code publish}：{@code POST /posts}（{@code publishNow}、一个平台、账号 id = 授权时得到的 Zernio 账号 id），头 {@code Idempotency-Key} =
 *       变体 id——同一键已成功再发返回 200 与原帖（Zernio 24 小时内的幂等）；处理中返回 409 idempotency_conflict → UNKNOWN_OUTCOME（不换提供方，稍后同键再试）。
 *       post.status published → Published，publishing / pending / scheduled → Pending，failed / partial（207）→ Rejected（按 errorCategory 归类）。
 *   <li>{@code status}：{@code GET /posts/:id}；指标 {@code GET /analytics?postId=}（impressions、likes、comments、shares、saves、clicks）。
 *       不声明 DELETE：Zernio 删除已发布的帖子返回 invalid_resource_state（要另调 unpublish，一期不做）。
 *   <li>账号授权：{@code GET /connect/{platform}?profileId=&redirect_url=} 取 authUrl（连接参数 {@code profile-id}）；已连接账号 {@code GET /accounts}，
 *       账号引用 = Zernio 账号 {@code _id}。令牌由 Zernio 保管。Pinterest 授权后还要选 board、Facebook 选主页（在 Zernio 的授权页里完成）。
 *   <li>错误：401 / 403 AUTH_FAILED；429 RATE_LIMITED（Retry-After）；5xx RETRYABLE；连不上 notSent；发帖读超时 UNKNOWN_OUTCOME；
 *       404 account_not_found BUSINESS_REJECTED ACCOUNT_NOT_LINKED；409 带 existingPostId（24 小时内同账号同内容）Rejected DUPLICATE_CONTENT；
 *       其余 4xx Rejected FORMAT_INVALID。日志与异常消息不写请求头与正文。
 * </ul>
 */
public class ZernioPublisher implements PublisherProvider {

    public static final String CODE = "zernio";
    static final String DEFAULT_BASE_URL = "https://zernio.com/api/v1";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);

    static final PublisherProfile PROFILE = new PublisherProfile(
            List.of(
                    new PlatformProfile(
                            Platform.PINTEREST,
                            Set.of(PostFormat.IMAGE, PostFormat.VIDEO),
                            500,
                            1,
                            Set.of(AspectRatio.PORTRAIT_2_3, AspectRatio.SQUARE_1_1, AspectRatio.VERTICAL_9_16),
                            true,
                            false,
                            false,
                            DailyCap.of(50),
                            CostModel.subscription()),
                    new PlatformProfile(
                            Platform.INSTAGRAM,
                            Set.of(PostFormat.IMAGE, PostFormat.CAROUSEL, PostFormat.VIDEO),
                            2200,
                            10,
                            Set.of(AspectRatio.SQUARE_1_1, AspectRatio.PORTRAIT_4_5, AspectRatio.VERTICAL_9_16),
                            false,
                            false,
                            false,
                            DailyCap.of(100),
                            CostModel.subscription()),
                    new PlatformProfile(
                            Platform.FACEBOOK,
                            Set.of(PostFormat.TEXT, PostFormat.IMAGE, PostFormat.CAROUSEL, PostFormat.VIDEO),
                            63206,
                            10,
                            Set.of(
                                    AspectRatio.SQUARE_1_1,
                                    AspectRatio.PORTRAIT_4_5,
                                    AspectRatio.LANDSCAPE_16_9,
                                    AspectRatio.VERTICAL_9_16),
                            true,
                            false,
                            false,
                            DailyCap.of(250),
                            CostModel.subscription()),
                    new PlatformProfile(
                            Platform.TIKTOK,
                            Set.of(PostFormat.VIDEO, PostFormat.CAROUSEL),
                            2200,
                            35,
                            Set.of(AspectRatio.VERTICAL_9_16),
                            false,
                            false,
                            false,
                            DailyCap.of(15),
                            CostModel.subscription())),
            EnumSet.of(PublishCapability.METRICS, PublishCapability.ACCOUNT_LINK, PublishCapability.MULTI_PLATFORM));

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Zernio", "1.0", PROFILE.capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return apiKey(ctx).isPresent()
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down("apiKey missing", ctx.clock().instant());
    }

    @Override
    public PublisherProfile profile() {
        return PROFILE;
    }

    @Override
    public PublishOutcome publish(CallContext ctx, PublishRequest req) {
        requireKey(ctx);
        ObjectNode body = json.createObjectNode();
        body.put("content", req.text());
        body.put("publishNow", true);
        var media = body.putArray("mediaItems");
        for (MediaItem m : req.media()) {
            media.addObject()
                    .put("type", m.type() == MediaItem.Type.VIDEO ? "video" : "image")
                    .put("url", m.url());
        }
        ObjectNode target = body.putArray("platforms").addObject();
        target.put("platform", network(req.platform()));
        target.put("accountId", req.accountRef());
        if (req.platform() == Platform.PINTEREST) {
            ObjectNode psd = target.putObject("platformSpecificData");
            req.linkOpt().ifPresent(l -> psd.put("link", l));
            if (req.title() != null && !req.title().isBlank()) {
                psd.put("title", req.title());
            }
        }
        ctx.budget().acquire("post", 1);
        Response r = send(ctx, "post", "POST", "/posts", body.toString(), req.idempotencyKey());
        if (r.status() == 404 && r.code().equals("account_not_found")) {
            throw SpiException.businessRejected(
                    PublishReasons.ACCOUNT_NOT_LINKED,
                    "zernio post: " + network(req.platform()) + " account not found");
        }
        if (r.status() == 409) {
            if (r.code().equals("idempotency_conflict")) {
                throw SpiException.unknownOutcome("zernio post: same key still processing", null);
            }
            return new PublishOutcome.Rejected(PublishReasons.DUPLICATE_CONTENT, "zernio 409 " + r.code());
        }
        if (r.status() / 100 != 2) {
            if (r.status() >= 400 && r.status() < 500 && r.status() != 401 && r.status() != 403 && r.status() != 429) {
                return new PublishOutcome.Rejected(
                        PublishReasons.FORMAT_INVALID, "zernio " + r.status() + " " + r.code());
            }
            throw classify("post", r);
        }
        JsonNode post = r.body().path("post");
        String id = post.path("_id").asString("");
        if (id.isEmpty()) {
            throw SpiException.unknownOutcome("zernio post: response without id", null);
        }
        ExternalPostRef ref = new ExternalPostRef(id, req.platform());
        JsonNode t = first(post.path("platforms"));
        String status = post.path("status").asString("").toLowerCase(Locale.ROOT);
        return switch (status) {
            case "published" -> published(ref, t);
            case "failed", "partial", "cancelled" ->
                new PublishOutcome.Rejected(
                        reasonOf(t == null ? "" : t.path("errorCategory").asString("")),
                        "zernio "
                                + (t == null ? status : t.path("errorCategory").asString(status)));
            default -> new PublishOutcome.Pending(ref, Duration.ofMinutes(1));
        };
    }

    private static PublishOutcome published(ExternalPostRef ref, JsonNode t) {
        String url = t == null ? "" : t.path("platformPostUrl").asString("");
        String pid = t == null ? "" : t.path("platformPostId").asString("");
        return new PublishOutcome.Published(ref, url.isEmpty() ? null : url, pid.isEmpty() ? null : pid);
    }

    @Override
    public PublishStatus status(CallContext ctx, ExternalPostRef ref) {
        requireKey(ctx);
        ctx.budget().acquire("status", 1);
        Response r = send(ctx, "status", "GET", "/posts/" + enc(ref.id()), null, null);
        if (r.status() == 404) {
            return PublishStatus.notFound();
        }
        if (r.status() / 100 != 2) {
            throw classify("status", r);
        }
        JsonNode post = r.body().path("post");
        JsonNode t = first(post.path("platforms"));
        String status = post.path("status").asString("").toLowerCase(Locale.ROOT);
        return switch (status) {
            case "published" -> {
                String url = t == null ? "" : t.path("platformPostUrl").asString("");
                yield PublishStatus.published(
                        url.isEmpty() ? null : url,
                        t == null ? null : t.path("platformPostId").asString(null));
            }
            case "failed", "partial" ->
                PublishStatus.failed(
                        reasonOf(t == null ? "" : t.path("errorCategory").asString("")), "zernio " + status);
            case "cancelled" -> new PublishStatus(PublishStatus.State.DELETED, null, null, null, null, null);
            default -> PublishStatus.pending(Duration.ofMinutes(1));
        };
    }

    @Override
    public Optional<MetricsPort> metrics() {
        return Optional.of((ctx, ref) -> {
            requireKey(ctx);
            ctx.budget().acquire("analytics", 1);
            Response r = send(ctx, "analytics", "GET", "/analytics?postId=" + enc(ref.id()), null, null);
            if (r.status() == 202 || r.status() == 404) {
                return Optional.empty();
            }
            if (r.status() / 100 != 2) {
                throw classify("analytics", r);
            }
            JsonNode p = first(r.body().path("posts"));
            if (p == null) {
                return Optional.empty();
            }
            JsonNode a = p.path("analytics");
            long impressions = Math.max(Math.max(lng(a, "impressions"), lng(a, "views")), lng(a, "reach"));
            long saves = lng(a, "saves");
            long engagements = lng(a, "likes") + lng(a, "comments") + lng(a, "shares") + saves;
            return Optional.of(new PostMetrics(
                    impressions,
                    engagements,
                    lng(a, "clicks"),
                    saves,
                    ctx.clock().instant()));
        });
    }

    @Override
    public Optional<AccountLinkPort> accountLink() {
        return Optional.of(new AccountLinkPort() {
            @Override
            public ConnectLink connectLink(CallContext ctx, ConnectRequest request) {
                requireKey(ctx);
                StringBuilder q = new StringBuilder("?redirect_url=").append(enc(request.redirectUrl()));
                ctx.setting("profile-id")
                        .filter(s -> !s.isBlank())
                        .ifPresent(id -> q.append("&profileId=").append(enc(id)));
                ctx.budget().acquire("connect", 1);
                Response r = send(ctx, "connect", "GET", "/connect/" + network(request.platform()) + q, null, null);
                if (r.status() / 100 != 2) {
                    throw classify("connect", r);
                }
                return new ConnectLink(r.body().path("authUrl").asString(""), null);
            }

            @Override
            public List<LinkedAccount> linkedAccounts(CallContext ctx) {
                requireKey(ctx);
                ctx.budget().acquire("accounts", 1);
                Response r = send(ctx, "accounts", "GET", "/accounts", null, null);
                if (r.status() / 100 != 2) {
                    throw classify("accounts", r);
                }
                List<LinkedAccount> out = new ArrayList<>();
                for (JsonNode a : r.body().path("accounts")) {
                    Platform p = platformOf(a.path("platform").asString(""));
                    String id = a.path("_id").asString("");
                    if (p == null || id.isEmpty() || !PROFILE.covers(p)) {
                        continue;
                    }
                    out.add(new LinkedAccount(
                            p,
                            id,
                            a.path("username").asString(null),
                            a.path("displayName").asString(null),
                            a.path("isActive").asBoolean(true) == false));
                }
                return out;
            }
        });
    }

    // ---------------------------------------------------------------- HTTP

    private record Response(int status, JsonNode body, HttpHeaders headers) {
        String code() {
            return body.path("code").asString("");
        }
    }

    private Response send(CallContext ctx, String op, String method, String path, String body, String idempotencyKey) {
        boolean write = body != null;
        Duration timeout = timeout(ctx);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + requireKey(ctx));
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        if (body != null) {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> res;
        try {
            res = client(timeout).send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw SpiException.notSent("zernio " + op + ": connect failed");
        } catch (HttpTimeoutException e) {
            throw write
                    ? SpiException.unknownOutcome("zernio " + op + ": read timeout", null)
                    : SpiException.retryable("zernio " + op + ": timeout");
        } catch (IOException e) {
            throw write
                    ? SpiException.unknownOutcome(
                            "zernio " + op + ": " + e.getClass().getSimpleName(), null)
                    : SpiException.retryable(
                            "zernio " + op + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw write
                    ? SpiException.unknownOutcome("zernio " + op + ": interrupted", null)
                    : SpiException.retryable("zernio " + op + ": interrupted");
        }
        JsonNode node;
        try {
            node = res.body() == null || res.body().isBlank() ? json.createObjectNode() : json.readTree(res.body());
        } catch (RuntimeException e) {
            if (res.statusCode() / 100 == 2) {
                throw write
                        ? SpiException.unknownOutcome("zernio " + op + ": unreadable response", null)
                        : SpiException.retryable("zernio " + op + ": unreadable response");
            }
            node = json.createObjectNode();
        }
        return new Response(res.statusCode(), node, res.headers());
    }

    private static SpiException classify(String op, Response r) {
        String text = "zernio " + op + " " + r.status() + (r.code().isEmpty() ? "" : " " + r.code());
        if (r.status() == 401 || r.status() == 403) {
            return SpiException.authFailed(text);
        }
        if (r.status() == 429) {
            Duration after = r.headers()
                    .firstValue("retry-after")
                    .map(ZernioPublisher::seconds)
                    .orElse(Duration.ofSeconds(Math.max(
                            1,
                            r.body().path("details").path("retryAfterSeconds").asLong(60))));
            return SpiException.rateLimited(text, after);
        }
        if (r.status() == 402) {
            return SpiException.quotaExhausted(text);
        }
        if (r.status() >= 500) {
            return SpiException.retryable(text);
        }
        return SpiException.invalidRequest(text);
    }

    static String reasonOf(String errorCategory) {
        String c = errorCategory == null ? "" : errorCategory.toLowerCase(Locale.ROOT);
        if (c.contains("content") || c.contains("policy")) {
            return PublishReasons.CONTENT_REJECTED;
        }
        if (c.contains("media")) {
            return PublishReasons.MEDIA_INVALID;
        }
        if (c.contains("duplicate")) {
            return PublishReasons.DUPLICATE_CONTENT;
        }
        return PublishReasons.OTHER;
    }

    static String network(Platform p) {
        return switch (p) {
            case X -> "twitter";
            case GOOGLE_MERCHANT -> "google-business";
            default -> p.name().toLowerCase(Locale.ROOT);
        };
    }

    static Platform platformOf(String network) {
        return switch (network) {
            case "pinterest" -> Platform.PINTEREST;
            case "instagram" -> Platform.INSTAGRAM;
            case "facebook" -> Platform.FACEBOOK;
            case "tiktok" -> Platform.TIKTOK;
            case "twitter" -> Platform.X;
            case "youtube" -> Platform.YOUTUBE;
            default -> null;
        };
    }

    private static JsonNode first(JsonNode array) {
        return array != null && array.isArray() && !array.isEmpty() ? array.get(0) : null;
    }

    private static long lng(JsonNode a, String name) {
        JsonNode v = a.path(name);
        return v.isNumber() ? Math.max(0, v.asLong()) : 0;
    }

    private static Duration seconds(String v) {
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(v.strip())));
        } catch (NumberFormatException e) {
            return Duration.ofSeconds(60);
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static Optional<String> apiKey(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank());
    }

    private static String requireKey(CallContext ctx) {
        return apiKey(ctx).orElseThrow(() -> SpiException.authFailed("zernio apiKey missing"));
    }

    static String baseUrl(CallContext ctx) {
        String b = ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse(DEFAULT_BASE_URL)
                .strip();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    static Duration timeout(CallContext ctx) {
        return ctx.setting("timeout-ms")
                .filter(s -> !s.isBlank())
                .map(s -> Duration.ofMillis(Long.parseLong(s.strip())))
                .orElse(DEFAULT_TIMEOUT);
    }

    private HttpClient client(Duration timeout) {
        return clients.computeIfAbsent(
                timeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .build());
    }
}
