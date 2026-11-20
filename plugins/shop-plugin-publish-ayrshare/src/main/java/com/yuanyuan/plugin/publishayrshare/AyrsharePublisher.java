package com.yuanyuan.plugin.publishayrshare;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.CostModel;
import com.yuanyuan.spi.publish.DailyCap;
import com.yuanyuan.spi.publish.DeletePort;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Ayrshare 发布提供方（平台 SPI 计划 G3，code {@value #CODE}；用户决定 G3-2：主用）。REST {@code https://api.ayrshare.com/api}，
 * {@code Authorization: Bearer <apiKey>}，Business 档以上可带 {@code Profile-Key}（凭证 profileKey，可空）。
 *
 * <ul>
 *   <li>{@code publish}「先查后发」：先 {@code GET /history} 找 notes = {@code pv:<幂等键>} 的帖子，成功或处理中的直接返回（超时重试不重复发）；
 *       没有则 {@code POST /post}（{@code idempotencyKey} = 幂等键 + 「.n」，n = 同键已失败的次数——Ayrshare 的幂等键用过一次就不能再用，
 *       失败的尝试也占用；notes 带幂等键）。TikTok 首次返回 id {@code pending} → Pending，之后 {@code status} 轮询。
 *   <li>{@code status}：{@code GET /post/:id}（success / pending / awaiting approval / error / deleted；不存在 400 code 221）。
 *   <li>指标 {@code POST /analytics/post}（各平台口径不同，换算成曝光、互动、外链点击、保存）；删帖 {@code DELETE /post}（已删 383 视为成功；
 *       Instagram、TikTok 已发出的帖子平台不允许删，UNSUPPORTED）。
 *   <li>账号授权：Premium 档没有连接链接接口，在 Ayrshare 后台连接（连接参数 {@code connect-url}，缺省后台的社媒账号页；dev 指 ayrshare-mock 的假授权页）；
 *       有 profileKey 时调 {@code POST /profiles/generateJWT} 取 5 分钟有效的链接。已连接账号 {@code GET /user}（activeSocialAccounts、displayNames），
 *       账号引用 = 平台名（一个 Ayrshare 用户每个平台一个账号）。令牌由 Ayrshare 保管。
 *   <li>错误：401 / 403 AUTH_FAILED；429 RATE_LIMITED（code 106 月度额度 QUOTA_EXHAUSTED）；5xx、连接 RETRYABLE（连不上 notSent）；发帖读超时
 *       UNKNOWN_OUTCOME；code 156（平台未连接）BUSINESS_REJECTED ACCOUNT_NOT_LINKED（growth 换备用）；107 / 110 / 137 重复内容、138 / 182
 *       媒体不合格、其余 4xx 内容被拒 → Rejected。日志与异常消息不写请求头与正文。
 * </ul>
 *
 * <p>真实服务未核实、待账号到位后复演：重复 idempotencyKey 的返回码（模拟服务用 186）、history 是否带回 notes、tikTokOptions 草稿字段名。
 */
public class AyrsharePublisher implements PublisherProvider {

    public static final String CODE = "ayrshare";
    static final String DEFAULT_BASE_URL = "https://api.ayrshare.com/api";
    static final String DEFAULT_CONNECT_URL = "https://app.ayrshare.com/social-accounts";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);
    static final String NOTE_PREFIX = "pv:";
    static final Set<Integer> DUPLICATE_CONTENT = Set.of(107, 110, 137);
    static final Set<Integer> MEDIA = Set.of(138, 182);
    static final int NOT_LINKED = 156;
    static final int DUPLICATE_KEY = 186;
    static final int MONTHLY_QUOTA = 106;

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
                            DailyCap.of(50),
                            CostModel.subscription()),
                    new PlatformProfile(
                            Platform.TIKTOK,
                            Set.of(PostFormat.VIDEO, PostFormat.CAROUSEL),
                            2200,
                            35,
                            Set.of(AspectRatio.VERTICAL_9_16),
                            false,
                            false,
                            true,
                            DailyCap.of(15),
                            CostModel.subscription())),
            EnumSet.of(
                    PublishCapability.METRICS,
                    PublishCapability.DELETE,
                    PublishCapability.ACCOUNT_LINK,
                    PublishCapability.MULTI_PLATFORM,
                    PublishCapability.DRAFT_TO_INBOX));

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Ayrshare", "1.0", PROFILE.capabilityNames());
    }

    /** 只看 API key 是否配置（不访问 Ayrshare）。 */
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

    // ---------------------------------------------------------------- 发布

    @Override
    public PublishOutcome publish(CallContext ctx, PublishRequest req) {
        requireKey(ctx);
        Prior prior = lookup(ctx, req);
        if (prior.found() != null) {
            return prior.found();
        }
        ObjectNode body = json.createObjectNode();
        body.put("post", req.text());
        body.putArray("platforms").add(network(req.platform()));
        ArrayNode media = body.putArray("mediaUrls");
        for (MediaItem m : req.media()) {
            media.add(m.url());
        }
        if (req.media().stream().anyMatch(m -> m.type() == MediaItem.Type.VIDEO)) {
            body.put("isVideo", true);
        }
        body.put("idempotencyKey", req.idempotencyKey() + "." + prior.failedAttempts());
        body.put("notes", NOTE_PREFIX + req.idempotencyKey());
        body.put("shortenLinks", false);
        if (req.platform() == Platform.PINTEREST) {
            ObjectNode pin = body.putObject("pinterestOptions");
            req.linkOpt().ifPresent(l -> pin.put("link", l));
            if (req.title() != null && !req.title().isBlank()) {
                pin.put("title", req.title());
            }
        }
        if (req.platform() == Platform.TIKTOK && req.draftToInbox()) {
            body.putObject("tikTokOptions").put("draft", true);
        }
        ctx.budget().acquire("post", 1);
        Response r = send(ctx, "post", "POST", "/post", body.toString(), true);
        if (!r.ok()) {
            int code = r.code();
            if (r.status() == 400 && code == DUPLICATE_KEY) {
                // 上一次其实已受理：再查一次
                Prior again = lookup(ctx, req);
                if (again.found() != null) {
                    return again.found();
                }
                throw SpiException.unknownOutcome(
                        "ayrshare post: duplicate idempotency key without a matching post", null);
            }
            if (r.status() == 400 && code == NOT_LINKED) {
                throw SpiException.businessRejected(
                        PublishReasons.ACCOUNT_NOT_LINKED, "ayrshare post: " + network(req.platform()) + " not linked");
            }
            if (r.status() >= 400 && r.status() < 500 && r.status() != 401 && r.status() != 403 && r.status() != 429) {
                return new PublishOutcome.Rejected(reasonOf(code), "ayrshare " + code + ": " + r.message());
            }
            throw classify("post", r);
        }
        JsonNode target = first(r.body().path("postIds"));
        String id = r.body().path("id").asString("");
        if (id.isEmpty()) {
            throw SpiException.unknownOutcome("ayrshare post: response without id", null);
        }
        ExternalPostRef ref = new ExternalPostRef(id, req.platform());
        return outcome(ref, target);
    }

    private record Prior(PublishOutcome found, int failedAttempts) {}

    /** 按 notes 找之前的尝试：成功或处理中的返回其结果；失败的计数（下一次用新的幂等键后缀）。 */
    private Prior lookup(CallContext ctx, PublishRequest req) {
        ctx.budget().acquire("history", 1);
        Response r;
        try {
            r = send(ctx, "history", "GET", "/history?lastDays=30&lastRecords=200", null, false);
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.RETRYABLE && !e.notSent()) {
                // 只是查询，还没发帖
                throw SpiException.notSent("ayrshare history: " + e.getMessage(), e);
            }
            throw e;
        }
        if (!r.ok()) {
            SpiException e = classify("history", r);
            throw e.kind() == SpiException.Kind.RETRYABLE ? SpiException.notSent(e.getMessage(), e) : e;
        }
        String note = NOTE_PREFIX + req.idempotencyKey();
        int failed = 0;
        JsonNode items = r.body().isArray() ? r.body() : r.body().path("history");
        for (JsonNode h : items) {
            if (!note.equals(h.path("notes").asString(""))) {
                continue;
            }
            String status = h.path("status").asString("").toLowerCase(Locale.ROOT);
            String id = h.path("id").asString("");
            if (id.isEmpty()) {
                continue;
            }
            if (status.equals("error") || status.equals("deleted")) {
                failed++;
                continue;
            }
            return new Prior(outcome(new ExternalPostRef(id, req.platform()), first(h.path("postIds"))), failed);
        }
        return new Prior(null, failed);
    }

    private static PublishOutcome outcome(ExternalPostRef ref, JsonNode target) {
        String pid = target == null ? "" : target.path("id").asString("");
        String st = target == null ? "" : target.path("status").asString("");
        if (pid.isEmpty() || pid.equals("pending") || st.equals("pending")) {
            return new PublishOutcome.Pending(ref, Duration.ofMinutes(1));
        }
        String url = target.path("postUrl").asString("");
        return new PublishOutcome.Published(ref, url.isEmpty() ? null : url, pid);
    }

    @Override
    public PublishStatus status(CallContext ctx, ExternalPostRef ref) {
        requireKey(ctx);
        ctx.budget().acquire("status", 1);
        Response r = send(ctx, "status", "GET", "/post/" + enc(ref.id()), null, false);
        if (!r.ok()) {
            if (r.status() == 400 && r.code() == 221) {
                return PublishStatus.notFound();
            }
            throw classify("status", r);
        }
        String status = r.body().path("status").asString("").toLowerCase(Locale.ROOT);
        JsonNode target = first(r.body().path("postIds"));
        return switch (status) {
            case "success" -> {
                String pid = target == null ? "" : target.path("id").asString("");
                if (pid.isEmpty() || pid.equals("pending")) {
                    yield PublishStatus.pending(Duration.ofMinutes(1));
                }
                String url = target.path("postUrl").asString("");
                yield PublishStatus.published(url.isEmpty() ? null : url, pid);
            }
            case "deleted" -> new PublishStatus(PublishStatus.State.DELETED, null, null, null, null, null);
            case "error" -> {
                JsonNode e = first(r.body().path("errors"));
                int code = e == null ? 0 : e.path("code").asInt(0);
                yield PublishStatus.failed(reasonOf(code), "ayrshare " + code);
            }
            default -> PublishStatus.pending(Duration.ofMinutes(1));
        };
    }

    // ---------------------------------------------------------------- 可选端口

    @Override
    public Optional<MetricsPort> metrics() {
        return Optional.of(this::metricsOf);
    }

    private Optional<PostMetrics> metricsOf(CallContext ctx, ExternalPostRef ref) {
        requireKey(ctx);
        ObjectNode body = json.createObjectNode();
        body.put("id", ref.id());
        body.putArray("platforms").add(network(ref.platform()));
        ctx.budget().acquire("analytics", 1);
        Response r = send(ctx, "analytics", "POST", "/analytics/post", body.toString(), false);
        if (!r.ok()) {
            if (r.status() == 400 && r.code() == 221) {
                return Optional.empty();
            }
            throw classify("analytics", r);
        }
        JsonNode a = r.body().path(network(ref.platform())).path("analytics");
        if (a.isMissingNode() || a.isNull()) {
            return Optional.empty();
        }
        long impressions =
                firstLong(a, "impression", "impressionCount", "viewsCount", "videoViews", "mediaView", "reachCount");
        long saves = firstLong(a, "save", "savedCount");
        long clicks = firstLong(a, "outboundClick", "clickCount", "pinClick");
        long engagements = firstLong(a, "likeCount")
                + firstLong(a, "commentsCount", "commentCount")
                + firstLong(a, "sharesCount", "shareCount")
                + saves;
        return Optional.of(new PostMetrics(
                impressions, engagements, clicks, saves, ctx.clock().instant()));
    }

    @Override
    public Optional<DeletePort> delete() {
        return Optional.of((ctx, ref) -> {
            requireKey(ctx);
            ObjectNode body = json.createObjectNode();
            body.put("id", ref.id());
            ctx.budget().acquire("delete", 1);
            Response r = send(ctx, "delete", "DELETE", "/post", body.toString(), false);
            if (r.ok() || (r.status() == 400 && (r.code() == 383 || r.code() == 114))) {
                return;
            }
            if (r.status() == 400) {
                throw SpiException.unsupported("ayrshare delete on " + ref.platform());
            }
            throw classify("delete", r);
        });
    }

    @Override
    public Optional<AccountLinkPort> accountLink() {
        return Optional.of(new AccountLinkPort() {
            @Override
            public ConnectLink connectLink(CallContext ctx, ConnectRequest request) {
                requireKey(ctx);
                Optional<String> profileKey =
                        ctx.credentials().get("profileKey").filter(s -> !s.isBlank());
                if (profileKey.isPresent()) {
                    ObjectNode body = json.createObjectNode();
                    body.put("profileKey", profileKey.get());
                    body.put("redirect", request.redirectUrl());
                    body.putArray("allowedSocial").add(network(request.platform()));
                    ctx.budget().acquire("link", 1);
                    Response r = send(ctx, "link", "POST", "/profiles/generateJWT", body.toString(), false);
                    if (!r.ok()) {
                        throw classify("link", r);
                    }
                    return new ConnectLink(
                            r.body().path("url").asString(""),
                            ctx.clock().instant().plus(Duration.ofMinutes(5)));
                }
                String base =
                        ctx.setting("connect-url").filter(s -> !s.isBlank()).orElse(DEFAULT_CONNECT_URL);
                String url = base + (base.contains("?") ? "&" : "?") + "platform=" + enc(network(request.platform()))
                        + "&redirect=" + enc(request.redirectUrl());
                return new ConnectLink(url, null);
            }

            @Override
            public List<LinkedAccount> linkedAccounts(CallContext ctx) {
                requireKey(ctx);
                ctx.budget().acquire("user", 1);
                Response r = send(ctx, "user", "GET", "/user", null, false);
                if (!r.ok()) {
                    throw classify("user", r);
                }
                List<LinkedAccount> out = new ArrayList<>();
                for (JsonNode n : r.body().path("activeSocialAccounts")) {
                    Platform p = platformOf(n.asString(""));
                    if (p == null || !PROFILE.covers(p)) {
                        continue;
                    }
                    String handle = null;
                    String display = null;
                    boolean refresh = false;
                    for (JsonNode d : r.body().path("displayNames")) {
                        if (network(p).equals(d.path("platform").asString(""))) {
                            handle = d.path("username").asString(null);
                            display = d.path("displayName").asString(null);
                            refresh = d.path("refreshRequired").asBoolean(false);
                        }
                    }
                    out.add(new LinkedAccount(p, network(p), handle, display, refresh));
                }
                return out;
            }
        });
    }

    // ---------------------------------------------------------------- HTTP

    private record Response(int status, JsonNode body, java.net.http.HttpHeaders headers) {
        boolean ok() {
            return status / 100 == 2 && !"error".equals(body.path("status").asString(""));
        }

        int code() {
            int c = body.path("code").asInt(0);
            if (c == 0) {
                JsonNode e = first(body.path("errors"));
                c = e == null ? 0 : e.path("code").asInt(0);
            }
            return c;
        }

        String message() {
            String m = body.path("message").asString("");
            if (m.isEmpty()) {
                JsonNode e = first(body.path("errors"));
                m = e == null ? "" : e.path("message").asString("");
            }
            return m.length() > 300 ? m.substring(0, 300) : m;
        }
    }

    private Response send(CallContext ctx, String op, String method, String path, String body, boolean write) {
        Duration timeout = timeout(ctx);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + requireKey(ctx));
        ctx.credentials().get("profileKey").filter(s -> !s.isBlank()).ifPresent(k -> b.header("Profile-Key", k));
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
            throw SpiException.notSent("ayrshare " + op + ": connect failed");
        } catch (HttpTimeoutException e) {
            throw write
                    ? SpiException.unknownOutcome("ayrshare " + op + ": read timeout", null)
                    : SpiException.retryable("ayrshare " + op + ": timeout");
        } catch (IOException e) {
            throw write
                    ? SpiException.unknownOutcome(
                            "ayrshare " + op + ": " + e.getClass().getSimpleName(), null)
                    : SpiException.retryable(
                            "ayrshare " + op + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw write
                    ? SpiException.unknownOutcome("ayrshare " + op + ": interrupted", null)
                    : SpiException.retryable("ayrshare " + op + ": interrupted");
        }
        JsonNode node;
        try {
            node = res.body() == null || res.body().isBlank() ? json.createObjectNode() : json.readTree(res.body());
        } catch (RuntimeException e) {
            if (res.statusCode() / 100 == 2) {
                throw write
                        ? SpiException.unknownOutcome("ayrshare " + op + ": unreadable response", null)
                        : SpiException.retryable("ayrshare " + op + ": unreadable response");
            }
            node = json.createObjectNode();
        }
        return new Response(res.statusCode(), node, res.headers());
    }

    static SpiException classify(String op, Response r) {
        int code = r.code();
        String text = "ayrshare " + op + " " + r.status() + (code == 0 ? "" : " code " + code);
        if (r.status() == 401 || r.status() == 403) {
            return SpiException.authFailed(text);
        }
        if (r.status() == 429) {
            if (code == MONTHLY_QUOTA) {
                return SpiException.quotaExhausted(text);
            }
            return SpiException.rateLimited(
                    text,
                    r.headers()
                            .firstValue("retry-after")
                            .map(AyrsharePublisher::seconds)
                            .orElse(Duration.ofSeconds(60)));
        }
        if (r.status() >= 500) {
            return SpiException.retryable(text);
        }
        return SpiException.invalidRequest(text);
    }

    static String reasonOf(int code) {
        if (DUPLICATE_CONTENT.contains(code)) {
            return PublishReasons.DUPLICATE_CONTENT;
        }
        if (MEDIA.contains(code)) {
            return PublishReasons.MEDIA_INVALID;
        }
        if (code == 101) {
            return PublishReasons.FORMAT_INVALID;
        }
        return PublishReasons.CONTENT_REJECTED;
    }

    // ---------------------------------------------------------------- 工具

    static String network(Platform p) {
        return switch (p) {
            case X -> "twitter";
            case GOOGLE_MERCHANT -> "gmb";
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

    private static long firstLong(JsonNode a, String... names) {
        for (String n : names) {
            JsonNode v = a.path(n);
            if (v.isNumber()) {
                return Math.max(0, v.asLong());
            }
        }
        return 0;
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
        return apiKey(ctx).orElseThrow(() -> SpiException.authFailed("ayrshare apiKey missing"));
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
