package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.csv.Csv;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.merchant.api.SellerOnboardingApi.SellerIdentity;
import com.yuanyuan.settlement.api.SellerIncomeApi;
import com.yuanyuan.settlement.api.SellerIncomeApi.SellerIncome;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 中国站平台入驻商家的报送数据（iteration-5 #1073）：身份信息（每季度向税务、每年 1 月和 7 月向市场监管部门）与季度收入信息。只导出数据，
 * 由运营按主管部门的表格上传。联营商家是平台的供货商，不在内。
 */
@Tag(name = "admin-seller-settlement")
@RestController
@RequestMapping("/api/admin/v1/settlement/sellers/tax-report")
@RequirePermission({Permissions.MERCHANT_REVIEW, Permissions.SETTLEMENT_SELLER})
class SellerTaxReportController {

    /** Excel 打开 UTF-8 的 CSV 需要的文件头。 */
    private static final String BOM = "\uFEFF";

    private final SellerOnboardingApi onboarding;
    private final SellerIncomeApi incomes;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    SellerTaxReportController(
            SellerOnboardingApi onboarding, SellerIncomeApi incomes, AuditApi audit, TransactionTemplate tx) {
        this.onboarding = onboarding;
        this.incomes = incomes;
        this.audit = audit;
        this.tx = tx;
    }

    /** @param year 如 2027；@param quarter 1–4，须已结束 */
    record SellerIncomeReportRequest(int year, int quarter) {}

    @Operation(operationId = "sellerIdentityReport", summary = "导出平台入驻商家身份信息 CSV（含联系人明文，记审计）")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    @PostMapping("/identities")
    ResponseEntity<byte[]> identities(HttpServletRequest http) {
        requireChinaSite();
        Csv csv = identityCsv(onboarding.marketplaceIdentities());
        return file(http, "seller:tax-report:identity", "ALL", "seller-identities", csv);
    }

    @Operation(operationId = "sellerIncomeReport", summary = "导出平台入驻商家一个季度的收入信息 CSV（记审计）")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    @PostMapping("/incomes")
    ResponseEntity<byte[]> incomes(@RequestBody SellerIncomeReportRequest req, HttpServletRequest http) {
        requireChinaSite();
        if (req.quarter() < 1 || req.quarter() > 4 || req.year() < 2020 || req.year() > 2100) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        LocalDate first = LocalDate.of(req.year(), req.quarter() * 3 - 2, 1);
        Instant from = first.atStartOfDay(SiteContext.businessZone()).toInstant();
        Instant to =
                first.plusMonths(3).atStartOfDay(SiteContext.businessZone()).toInstant();
        if (to.isAfter(Instant.now())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Csv csv = incomeCsv(onboarding.marketplaceIdentities(), incomes.income(from, to));
        String period = req.year() + "Q" + req.quarter();
        return file(http, "seller:tax-report:income", period, "seller-incomes-" + period, csv);
    }

    static Csv identityCsv(List<SellerIdentity> sellers) {
        Csv csv = new Csv().header("店铺唯一标识", "店铺名称", "商家名称", "统一社会信用代码", "主体类型", "经营地址", "联系人", "联系电话", "状态", "入驻日期");
        for (SellerIdentity s : sellers) {
            csv.row(
                    s.sellerId(),
                    s.shopName(),
                    s.legalName(),
                    s.registrationNo(),
                    "COMPANY".equals(s.businessType()) ? "企业" : "个体工商户",
                    s.address(),
                    s.contactName(),
                    s.contactPhone(),
                    status(s.status()),
                    s.joinedAt().atZone(SiteContext.businessZone()).toLocalDate());
        }
        return csv;
    }

    static Csv incomeCsv(List<SellerIdentity> identities, List<SellerIncome> rows) {
        Map<Long, SellerIdentity> sellers =
                identities.stream().collect(Collectors.toMap(SellerIdentity::sellerId, Function.identity()));
        Csv csv = new Csv()
                .header("店铺唯一标识", "店铺名称", "商家名称", "统一社会信用代码", "收入总额", "退款金额", "收入净额", "支付给平台的佣金和服务费", "净订单数", "币种");
        for (SellerIncome i : rows) {
            SellerIdentity s = sellers.get(i.sellerId());
            csv.row(
                    i.sellerId(),
                    s == null ? "" : s.shopName(),
                    s == null ? "" : s.legalName(),
                    s == null ? "" : s.registrationNo(),
                    i.sales().toPlainString(),
                    i.refunds().toPlainString(),
                    i.net().toPlainString(),
                    i.platformFees().toPlainString(),
                    i.orders(),
                    i.currency());
        }
        return csv;
    }

    private static String status(String s) {
        return switch (s) {
            case "ACTIVE" -> "经营中";
            case "SUSPENDED" -> "已暂停";
            case "CLOSED" -> "已关闭";
            default -> s;
        };
    }

    private static void requireChinaSite() {
        if (!SiteContext.chinaSite()) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    /** 审计写不进就不给文件。 */
    private ResponseEntity<byte[]> file(HttpServletRequest http, String action, String target, String name, Csv csv) {
        String content = BOM + csv.content();
        tx.executeWithoutResult(st -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                null,
                action,
                "SELLER_TAX_REPORT",
                target,
                Map.of("rows", csv.rows(), "sha256", Csv.sha256(content)),
                null,
                http.getRemoteAddr())));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".csv\"")
                .body(content.getBytes(StandardCharsets.UTF_8));
    }
}
