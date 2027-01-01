package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.GroupSaleAdminApi;
import com.yuanyuan.growth.api.GroupSaleAdminApi.GroupSaleChannel;
import com.yuanyuan.growth.api.GroupSaleAdminApi.GroupSaleDetail;
import com.yuanyuan.growth.api.GroupSaleAdminApi.GroupSaleStats;
import com.yuanyuan.growth.api.GroupSaleAdminApi.GroupSaleSummary;
import com.yuanyuan.growth.api.GroupSaleAdminApi.SaveGroupSaleCommand;
import com.yuanyuan.growth.api.GroupSaleApi.GroupSaleItem;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 微信群群选（cn-#168；页面「营销与导购 → 群选活动」）。查看 growth:read，其余 growth:edit（写审计 growth:group-sale:*）。
 * 卡片图由后台页面在浏览器里拼好后直传对象存储，这里只签发上传地址。
 */
@Tag(name = "admin-growth-group-sale")
@RestController
@RequestMapping("/api/admin/v1/growth/group-sales")
class GroupSaleAdminController {

    /** 小程序群选页（uxapp），参数 scene / code 为分享码。 */
    static final String MINI_PROGRAM_PAGE = "pages/promotion/group-sale/index";

    private static final Set<String> ENV_VERSIONS = Set.of("release", "trial", "develop");

    private final GroupSaleAdminApi sales;
    private final ProductMediaApi media;
    private final MiniProgramCodeClient codes;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    GroupSaleAdminController(
            GroupSaleAdminApi sales,
            ProductMediaApi media,
            MiniProgramCodeClient codes,
            AuditApi audit,
            AdminIdempotency idempotency) {
        this.sales = sales;
        this.media = media;
        this.codes = codes;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    /** @param sales 实付减退款 */
    record GrwGroupSaleStats(long opens, long orders, String sales, String currency) {
        static GrwGroupSaleStats of(GroupSaleStats s) {
            return new GrwGroupSaleStats(
                    s.opens(),
                    s.orders(),
                    s.sales().toPlainString(),
                    s.sales().currency().getCurrencyCode());
        }
    }

    record GrwGroupSaleSummary(
            String saleId, String title, Instant endsAt, String status, int itemCount, GrwGroupSaleStats stats) {}

    record GrwGroupSaleItem(
            String productId, String title, String imageUrl, String price, boolean priceVaries, boolean available) {}

    record GrwGroupSaleChannel(String channelId, String code, String name, GrwGroupSaleStats stats) {}

    record GrwGroupSale(
            String saleId,
            String title,
            String messageText,
            Instant endsAt,
            String status,
            String cardImageUrl,
            boolean cardStale,
            int version,
            Instant publishedAt,
            List<GrwGroupSaleItem> items,
            List<GrwGroupSaleChannel> channels,
            List<String> deliveryModes) {}

    /**
     * @param version 修改时必填
     * @param productIds 第一件是主推
     * @param deliveryModes 开放的配送方式 EXPRESS / PICKUP / INSTANT（同城即时配送），至少一种；不传时新建为前两种开放、修改时不变
     */
    record GrwSaveGroupSaleRequest(
            Integer version,
            String title,
            String messageText,
            Instant endsAt,
            List<String> productIds,
            String cardImageUrl,
            List<String> deliveryModes) {}

    record GrwGroupSaleVersionRequest(int version) {}

    record GrwGroupSaleChannelRequest(String name) {}

    record GrwGroupSaleUploadRequest(String contentType, long sizeBytes) {}

    record GrwGroupSaleUploadTicket(String putUrl, String publicUrl, String contentType) {}

    /** @param imageBase64 小程序码图片（JPEG），不带 data: 前缀 */
    record GrwGroupSaleQrCode(String imageBase64) {}

    @Operation(operationId = "groupSaleList", summary = "群选列表（最近 200 期，带合计）")
    @GetMapping
    @RequirePermission(Permissions.GROWTH_READ)
    List<GrwGroupSaleSummary> list() {
        return sales.list().stream().map(GroupSaleAdminController::of).toList();
    }

    @Operation(operationId = "groupSaleGet", summary = "一期群选（商品现价、各群的打开与下单）")
    @GetMapping("/{saleId}")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwGroupSale get(@PathVariable String saleId) {
        return of(sales.get(id(saleId)));
    }

    @Operation(operationId = "groupSaleCreate", summary = "新建群选（草稿）")
    @PostMapping
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSale create(
            @RequestBody GrwSaveGroupSaleRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return write("create", idempotencyKey, req, http, () -> sales.create(command(req, http)));
    }

    @Operation(operationId = "groupSaleUpdate", summary = "改群选（已结束的不能改）")
    @PutMapping("/{saleId}")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSale update(
            @PathVariable String saleId,
            @RequestBody GrwSaveGroupSaleRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        if (req.version() == null) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return write(
                "update",
                idempotencyKey,
                Map.of("saleId", saleId, "body", req),
                http,
                () -> sales.update(id(saleId), req.version(), command(req, http)));
    }

    @Operation(operationId = "groupSalePublish", summary = "发布群选（条件不满足 GRW_GROUP_SALE_NOT_READY）")
    @PostMapping("/{saleId}/publish")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSale publish(
            @PathVariable String saleId,
            @RequestBody GrwGroupSaleVersionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return write(
                "publish",
                idempotencyKey,
                Map.of("saleId", saleId, "version", req.version()),
                http,
                () -> sales.publish(id(saleId), req.version()));
    }

    @Operation(operationId = "groupSaleEnd", summary = "提前结束群选（不能恢复）")
    @PostMapping("/{saleId}/end")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSale end(
            @PathVariable String saleId,
            @RequestBody GrwGroupSaleVersionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return write(
                "end",
                idempotencyKey,
                Map.of("saleId", saleId, "version", req.version()),
                http,
                () -> sales.end(id(saleId), req.version()));
    }

    @Operation(operationId = "groupSaleAddChannel", summary = "加一个微信群（生成分享码）")
    @PostMapping("/{saleId}/channels")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSale addChannel(
            @PathVariable String saleId,
            @RequestBody GrwGroupSaleChannelRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return write(
                "add-channel",
                idempotencyKey,
                Map.of("saleId", saleId, "body", req),
                http,
                () -> sales.addChannel(id(saleId), req.name()));
    }

    @Operation(operationId = "groupSaleCardUpload", summary = "签发卡片图上传地址（浏览器直传，PUT 时带相同 Content-Type）")
    @PostMapping("/card-uploads")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwGroupSaleUploadTicket cardUpload(@RequestBody GrwGroupSaleUploadRequest req) {
        ProductMediaApi.UploadTicket t =
                media.createImageUpload("group-sale-card.jpg", req.contentType(), req.sizeBytes());
        return new GrwGroupSaleUploadTicket(t.putUrl(), t.publicUrl(), t.contentType());
    }

    @Operation(
            operationId = "groupSaleQrCode",
            summary = "某个群的小程序码：用手机扫开页面后转发到这个群（envVersion：release / trial / develop）")
    @GetMapping("/{saleId}/channels/{channelId}/qr-code")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwGroupSaleQrCode qrCode(
            @PathVariable String saleId,
            @PathVariable String channelId,
            @RequestParam(defaultValue = "release") String envVersion) {
        if (!ENV_VERSIONS.contains(envVersion)) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        long cid = id(channelId);
        String code = sales.get(id(saleId)).channels().stream()
                .filter(c -> c.channelId() == cid)
                .map(GroupSaleChannel::code)
                .findFirst()
                .orElseThrow(() -> new BizException(GrowthError.GRW_GROUP_SALE_NOT_FOUND));
        return new GrwGroupSaleQrCode(
                Base64.getEncoder().encodeToString(codes.unlimited(code, MINI_PROGRAM_PAGE, envVersion)));
    }

    // ---------------------------------------------------------------- 内部

    private GrwGroupSale write(
            String action, String key, Object request, HttpServletRequest http, Supplier<GroupSaleDetail> call) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(), "growth.admin.group-sale." + action, key, request, GrwGroupSale.class, () -> {
                    GroupSaleDetail d = call.get();
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "growth:group-sale:" + action,
                            "GRW_GROUP_SALE",
                            String.valueOf(d.saleId()),
                            Map.of("title", d.title(), "status", d.status(), "version", d.version()),
                            null,
                            http.getRemoteAddr()));
                    return of(d);
                });
    }

    private static SaveGroupSaleCommand command(GrwSaveGroupSaleRequest req, HttpServletRequest http) {
        return new SaveGroupSaleCommand(
                req.title(),
                req.messageText(),
                req.endsAt(),
                req.productIds() == null
                        ? List.of()
                        : req.productIds().stream()
                                .map(GroupSaleAdminController::id)
                                .toList(),
                req.cardImageUrl(),
                Auth.admin(http).accountId(),
                req.deliveryModes());
    }

    private static long id(String raw) {
        return PostAdminController.id(raw);
    }

    private static GrwGroupSaleSummary of(GroupSaleSummary s) {
        return new GrwGroupSaleSummary(
                String.valueOf(s.saleId()),
                s.title(),
                s.endsAt(),
                s.status(),
                s.itemCount(),
                GrwGroupSaleStats.of(s.stats()));
    }

    private static GrwGroupSale of(GroupSaleDetail d) {
        return new GrwGroupSale(
                String.valueOf(d.saleId()),
                d.title(),
                d.messageText(),
                d.endsAt(),
                d.status(),
                d.cardImageUrl(),
                d.cardStale(),
                d.version(),
                d.publishedAt(),
                d.items().stream().map(GroupSaleAdminController::of).toList(),
                d.channels().stream()
                        .map(c -> new GrwGroupSaleChannel(
                                String.valueOf(c.channelId()), c.code(), c.name(), GrwGroupSaleStats.of(c.stats())))
                        .toList(),
                d.deliveryModes());
    }

    private static GrwGroupSaleItem of(GroupSaleItem i) {
        return new GrwGroupSaleItem(
                String.valueOf(i.productId()),
                i.title(),
                i.imageUrl(),
                plain(i.price()),
                i.priceVaries(),
                i.available());
    }

    private static String plain(Money m) {
        return m == null ? null : m.toPlainString();
    }
}
