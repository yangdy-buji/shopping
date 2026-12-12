package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.PostAdminApi.RenderCommand;
import com.yuanyuan.growth.api.PostAdminApi.RenderedImage;
import com.yuanyuan.growth.domain.RenderSignature;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 模板出图（平台 SPI 计划 G2 步骤 3，待定 G2-1 推荐方案）：平台不加 HTML 转图片的依赖，由买家站 Next.js 自带的 next/og 渲染。
 * 后端用共享密钥签名（{@link RenderSignature}，5 分钟内有效）后经买家站内网地址取 PNG（只走内网，网关对公网屏蔽 /api/internal/），
 * 存对象存储公开前缀 {@code assets/<sha256>.png}（与素材库转存同一约定，G1b），登记为 OWN 素材（授权全部范围）。
 *
 * <p>图片只取变体里社媒可用的素材；已转存的用对象地址，尚未转存的外部图片用原地址。
 * 买家站拉图失败时用占位底色出图，不让整张失败。
 */
@Component
class TemplateRenderer {

    private static final Logger log = LoggerFactory.getLogger(TemplateRenderer.class);

    static final long MAX_PNG_BYTES = 8L * 1024 * 1024;

    private final GrowthRepository repo;
    private final GrowthSettings settings;
    private final ProductFacts facts;
    private final AssetApi assets;
    private final PostViews views;
    private final ObjectProvider<ObjectStorage> storage;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    TemplateRenderer(
            GrowthRepository repo,
            GrowthSettings settings,
            ProductFacts facts,
            AssetApi assets,
            PostViews views,
            ObjectProvider<ObjectStorage> storage,
            Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.facts = facts;
        this.assets = assets;
        this.views = views;
        this.storage = storage;
        this.clock = clock;
    }

    /**
     * 用模板为帖子变体出一张图：模板或比例不合法抛 GRW_INVALID，出图未配置或没有对象存储抛 GRW_RENDER_UNAVAILABLE，帖子或变体不存在抛对应错误。
     * 图片取变体里可用于社媒的素材（collage 最多 4 张，其余 1 张），标题取叠字、帖子标题或主题，副标题为首个商品价格；签名 5 分钟内有效。
     * 经买家站内网 /api/internal/post-template/<模板> 取 PNG（非 200、非 PNG、为空或超过 8 MB 抛 GRW_RENDER_UNAVAILABLE），
     * 存 assets/<sha256>.png 并登记为 OWN 素材（来源 POST:<帖子 id>），返回素材 id、地址与宽高。
     */
    RenderedImage render(RenderCommand cmd) {
        settings.requireEnabled();
        String template = cmd.template() == null ? "" : cmd.template().strip().toLowerCase();
        if (!RenderSignature.TEMPLATES.contains(template) || !RenderSignature.RATIOS.contains(cmd.ratio())) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        ObjectStorage s = storage.getIfAvailable();
        if (!settings.renderConfigured() || s == null) {
            throw new BizException(GrowthError.GRW_RENDER_UNAVAILABLE);
        }
        PostRow p = repo.findPost(cmd.postId()).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
        VariantRow v = repo.variantsOf(p.id()).stream()
                .filter(x -> x.id() == cmd.variantId())
                .findFirst()
                .orElseThrow(() -> new BizException(GrowthError.GRW_VARIANT_NOT_FOUND));
        List<Long> productIds = GrowthJson.longs(p.productIdsJson());
        Map<Long, ProductFacts.Fact> fs = facts.load(productIds);
        ProductFacts.Fact first = productIds.isEmpty() ? null : fs.get(productIds.getFirst());

        List<String> images = new ArrayList<>();
        List<Long> ids = GrowthJson.longs(v.assetIdsJson());
        if (!ids.isEmpty()) {
            UsableResult u = assets.usable(ids, LicenseScope.SOCIAL_ORGANIC);
            int max = template.equals("collage") ? 4 : 1;
            for (Long id : ids) {
                if (images.size() >= max || !u.usable().contains(id)) {
                    continue;
                }
                String url = views.objectUrl(assets.get(id));
                if (url != null) {
                    images.add(url);
                }
            }
        }
        String title = firstNonBlank(v.overlayText(), p.title(), p.topic());
        String sub = first == null || first.price() == null
                ? ""
                : "$" + first.price().toPlainString();
        long exp = clock.instant().plus(Duration.ofMinutes(5)).getEpochSecond();
        String sig = RenderSignature.sign(
                settings.renderKey(), RenderSignature.canonical(template, cmd.ratio(), title, sub, exp, images));
        StringBuilder q = new StringBuilder();
        q.append("ratio=")
                .append(enc(cmd.ratio()))
                .append("&title=")
                .append(enc(RenderSignature.clean(title)))
                .append("&sub=")
                .append(enc(RenderSignature.clean(sub)))
                .append("&exp=")
                .append(exp);
        for (String img : images) {
            q.append("&img=").append(enc(RenderSignature.clean(img)));
        }
        q.append("&sig=").append(sig);
        URI uri = URI.create(settings.buyerInternalUrl() + "/api/internal/post-template/" + template + "?" + q);
        byte[] png = fetch(uri);
        int[] wh = RenderSignature.size(cmd.ratio());
        String sha = sha256(png);
        // 公开前缀 assets/ 按内容寻址（与素材库转存同一约定，G1b platform-spi #732）：发布服务可直接取公开地址
        String key = "assets/" + sha + ".png";
        s.put(key, "image/png", png);
        AssetView a = assets.register(new RegisterAssetCommand(
                "IMAGE",
                null,
                key,
                sha,
                wh[0],
                wh[1],
                AssetApi.SOURCE_OWN,
                "POST:" + p.id(),
                null,
                "template " + template + " " + cmd.ratio(),
                null,
                first == null ? null : first.productId(),
                cmd.operatorId()));
        log.info("帖子 {} 变体 {} 模板出图 {} {} → 素材 {}", p.id(), v.id(), template, cmd.ratio(), a.assetId());
        return new RenderedImage(a.assetId(), views.objectUrl(a), wh[0], wh[1]);
    }

    private byte[] fetch(URI uri) {
        try {
            HttpResponse<InputStream> r = http.send(
                    HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofSeconds(30))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = r.body()) {
                String type = r.headers().firstValue("content-type").orElse("");
                if (r.statusCode() != 200 || !type.startsWith("image/png")) {
                    log.warn("模板出图失败：买家站返回 {}", r.statusCode());
                    throw new BizException(GrowthError.GRW_RENDER_UNAVAILABLE);
                }
                byte[] b = in.readNBytes((int) MAX_PNG_BYTES + 1);
                if (b.length > MAX_PNG_BYTES || b.length == 0) {
                    throw new BizException(GrowthError.GRW_RENDER_UNAVAILABLE);
                }
                return b;
            }
        } catch (IOException e) {
            log.warn("模板出图失败：买家站不可达（{}）", e.getClass().getSimpleName());
            throw new BizException(GrowthError.GRW_RENDER_UNAVAILABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(GrowthError.GRW_RENDER_UNAVAILABLE);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String firstNonBlank(String... ss) {
        for (String s : ss) {
            if (s != null && !s.isBlank()) {
                return s.strip();
            }
        }
        return "";
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
