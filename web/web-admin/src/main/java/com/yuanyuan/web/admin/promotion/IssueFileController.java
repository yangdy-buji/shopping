package com.yuanyuan.web.admin.promotion;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 上传文件发券（管理后台 #17“发券”；变更 iteration-4 #385）：签发名单 CSV 的预签名 PUT（text/csv，≤ 1 MB，10 分钟），浏览器直传对象存储，
 * 随后在 POST /issues 带 fileKey 发券。文件只含买家 id，不含个人信息；对象为私有前缀，由存储生命周期规则清理。
 */
@Tag(name = "admin-promotion")
@RestController
@RequestMapping("/api/admin/v1/promotion/issues")
class IssueFileController {

    static final Duration TTL = Duration.ofMinutes(10);
    static final String CONTENT_TYPE = "text/csv";

    private final ObjectStorage storage;
    private final Clock clock;

    IssueFileController(ObjectStorage storage, Clock clock) {
        this.storage = storage;
        this.clock = clock;
    }

    record IssueFileRequest(Long contentLength) {}

    /** PUT uploadUrl 时必须带 headers 中的请求头。 */
    record IssueFileTicket(String fileKey, String uploadUrl, Map<String, String> headers, Instant expiresAt) {}

    @Operation(summary = "签发名单 CSV 上传（预签名 PUT，text/csv ≤ 1 MB；每行第一列为买家 id）")
    @RequirePermission(Permissions.PROMOTION_ISSUE)
    @PostMapping("/uploads")
    IssueFileTicket upload(@RequestBody IssueFileRequest req) {
        long size = req == null || req.contentLength() == null ? 0 : req.contentLength();
        if (size <= 0 || size > PromotionAdminApi.ISSUE_FILE_MAX_BYTES) {
            throw new BizException(
                    PromotionError.PROMO_RULE_INVALID,
                    com.yuanyuan.common.i18n.MessageText.variant(
                            PromotionError.PROMO_RULE_INVALID, "audienceFileMissing"));
        }
        LocalDate d = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        String key = PromotionAdminApi.ISSUE_FILE_PREFIX
                + "%d/%02d/%s.csv"
                        .formatted(
                                d.getYear(),
                                d.getMonthValue(),
                                UUID.randomUUID().toString().replace("-", ""));
        ObjectStorage.PresignedPut put = storage.presignPut(key, CONTENT_TYPE, size, TTL);
        return new IssueFileTicket(
                key,
                put.url(),
                Map.of("Content-Type", CONTENT_TYPE, "Content-Length", String.valueOf(size)),
                put.expiresAt());
    }
}
