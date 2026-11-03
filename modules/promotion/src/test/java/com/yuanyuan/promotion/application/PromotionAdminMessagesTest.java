package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.PromotionAdminApi.CompensationCouponCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.GenerateCodesCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.IssueCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.IssueTarget;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchMapper;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import java.time.Clock;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * 发券与优惠码管理的参数校验：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。
 * 英文与迁移前写死的文案逐字一致。
 */
class PromotionAdminMessagesTest {

    private final CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
    private final PromoCodeMapper codes = mock(PromoCodeMapper.class);
    private final CouponIssueBatchMapper batches = mock(CouponIssueBatchMapper.class);
    private final PromoCodeAdmin codeAdmin =
            new PromoCodeAdmin(templates, codes, mock(IdGenerator.class), Clock.systemUTC());
    private final CouponDistributionAdmin distribution = new CouponDistributionAdmin(
            templates,
            mock(CouponMapper.class),
            batches,
            mock(CouponIssuer.class),
            mock(IssueBatchRunner.class),
            mock(BuyerCouponService.class),
            storageProvider(),
            Clock.systemUTC());

    @SuppressWarnings("unchecked")
    private static org.springframework.beans.factory.ObjectProvider<com.yuanyuan.common.storage.ObjectStorage>
            storageProvider() {
        com.yuanyuan.common.storage.ObjectStorage storage = mock(com.yuanyuan.common.storage.ObjectStorage.class);
        org.mockito.Mockito.when(
                        storage.get(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(i -> java.util.Optional.ofNullable(FILES.get((String) i.getArgument(0))));
        org.springframework.beans.factory.ObjectProvider<com.yuanyuan.common.storage.ObjectStorage> p =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(p.getIfAvailable()).thenReturn(storage);
        return p;
    }

    private static final java.util.Map<String, byte[]> FILES = java.util.Map.of(
            "promotion/issue-list/bad.csv", "buyer_id\n12\nabc\n".getBytes(),
            "promotion/issue-list/empty.csv", "buyer_id\n".getBytes());

    private static void expect(ThrowingCallable call, String code, String key, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.messageKey()).isEqualTo(key);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    private CouponTemplateRow template(Distribution d, TemplateStatus status, CouponPurpose purpose) {
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 5L;
        t.sellerId = 1L;
        t.distribution = d.name();
        t.status = status.name();
        t.purpose = purpose.name();
        t.bearer = "SELLER";
        when(templates.selectById(5L)).thenReturn(t);
        return t;
    }

    private static GenerateCodesCommand codesCmd(
            String batchNo, CodeKind kind, String publicCode, Integer count, Integer max) {
        return new GenerateCodesCommand(batchNo, 1L, 5L, kind, publicCode, count, max, null, 9L);
    }

    @Test
    void promoCodeValidation() {
        String rule = "PROMO_RULE_INVALID";
        expect(
                () -> codeAdmin.generateCodes(codesCmd(" ", CodeKind.PUBLIC, "SAVE10", null, 10)),
                rule,
                "PROMO_RULE_INVALID.codeBatchNoRequired",
                "batchNo is required (up to 32 characters).");
        template(Distribution.CLAIM, TemplateStatus.ACTIVE, CouponPurpose.MARKETING);
        expect(
                () -> codeAdmin.generateCodes(codesCmd("B1", CodeKind.PUBLIC, "SAVE10", null, 10)),
                rule,
                "PROMO_RULE_INVALID.codeTemplate",
                "Choose a coupon distributed by promo code.");
        template(Distribution.CODE, TemplateStatus.ACTIVE, CouponPurpose.MARKETING);
        expect(
                () -> codeAdmin.generateCodes(codesCmd("B1", CodeKind.PUBLIC, "a!", null, 10)),
                rule,
                "PROMO_RULE_INVALID.codeFormat",
                "Use 4 to 32 letters, digits, '-' or '_'.");
        expect(
                () -> codeAdmin.generateCodes(codesCmd("B1", CodeKind.PUBLIC, "SAVE10", null, null)),
                rule,
                "PROMO_RULE_INVALID.publicCodeLimit",
                "Set a redemption limit for a public code.");
        when(codes.insert(any(PromoCodeRow.class))).thenThrow(new DuplicateKeyException("dup"));
        expect(
                () -> codeAdmin.generateCodes(codesCmd("B1", CodeKind.PUBLIC, "SAVE10", null, 10)),
                rule,
                "PROMO_RULE_INVALID.codeExists",
                "This code already exists.");
        expect(
                () -> codeAdmin.generateCodes(codesCmd("B1", CodeKind.ONE_TIME, null, 0, null)),
                rule,
                "PROMO_RULE_INVALID.codeCount",
                "Generate 1 to 10,000 codes.");
        expect(
                () -> codeAdmin.disableCode(1L, 404L, 9L),
                "PROMO_CODE_INVALID",
                "PROMO_CODE_INVALID.notFound",
                "Promo code not found.");
    }

    @Test
    void issueValidation() {
        String rule = "PROMO_RULE_INVALID";
        IssueTarget list = new IssueTarget.BuyerList(List.of());
        expect(
                () -> distribution.issue(new IssueCommand(" ", 1L, 5L, list, false, 9L)),
                rule,
                "PROMO_RULE_INVALID.batchNoRequired",
                "batchNo is required.");
        template(Distribution.CLAIM, TemplateStatus.DRAFT, CouponPurpose.MARKETING);
        expect(
                () -> distribution.issue(new IssueCommand("B1", 1L, 5L, list, false, 9L)),
                "PROMO_NOT_CLAIMABLE",
                "PROMO_NOT_CLAIMABLE.inactiveTemplate",
                "Activate the coupon before issuing it.");
        template(Distribution.CLAIM, TemplateStatus.ACTIVE, CouponPurpose.MARKETING);
        expect(
                () -> distribution.issue(new IssueCommand("B1", 1L, 5L, new IssueTarget.Segment("VIP"), false, 9L)),
                rule,
                "PROMO_RULE_INVALID.audienceSegment",
                "Audience segments are not available yet.");
        expect(
                () -> distribution.issue(new IssueCommand("B1", 1L, 5L, new IssueTarget.UploadedFile("k"), false, 9L)),
                rule,
                "PROMO_RULE_INVALID.audienceFileMissing",
                "The uploaded file was not found or is larger than 1 MB. Upload the CSV again.");
        expect(
                () -> distribution.issue(new IssueCommand(
                        "B1", 1L, 5L, new IssueTarget.UploadedFile("promotion/issue-list/none.csv"), false, 9L)),
                rule,
                "PROMO_RULE_INVALID.audienceFileMissing",
                "The uploaded file was not found or is larger than 1 MB. Upload the CSV again.");
        expect(
                () -> distribution.issue(new IssueCommand(
                        "B1", 1L, 5L, new IssueTarget.UploadedFile("promotion/issue-list/bad.csv"), false, 9L)),
                rule,
                "PROMO_RULE_INVALID.audienceFileLine",
                "Line 3 of the file is not a buyer ID.");
        expect(
                () -> distribution.issue(new IssueCommand(
                        "B1", 1L, 5L, new IssueTarget.UploadedFile("promotion/issue-list/empty.csv"), false, 9L)),
                rule,
                "PROMO_RULE_INVALID.buyerIdCount",
                "Provide 1 to 10,000 buyer IDs.");
        expect(
                () -> distribution.issue(new IssueCommand("B1", 1L, 5L, list, false, 9L)),
                rule,
                "PROMO_RULE_INVALID.buyerIdCount",
                "Provide 1 to 10,000 buyer IDs.");
        expect(
                () -> distribution.getIssueBatch(1L, "missing"),
                "PROMO_TEMPLATE_NOT_FOUND",
                "PROMO_TEMPLATE_NOT_FOUND.issueBatch",
                "Issue batch not found.");
    }

    @Test
    void compensationValidation() {
        String rule = "PROMO_RULE_INVALID";
        expect(
                () -> distribution.issueCompensationCoupon(
                        new CompensationCouponCommand(null, 7L, Money.usd("5"), null, 0)),
                rule,
                "PROMO_RULE_INVALID.compensationRequired",
                "compensationNo and buyerId are required.");
        expect(
                () -> distribution.issueCompensationCoupon(
                        new CompensationCouponCommand("C1", 7L, Money.usd("0"), null, 0)),
                rule,
                "PROMO_RULE_INVALID.compensationAmount",
                "The compensation amount must be positive.");
        expect(
                () -> distribution.issueCompensationCoupon(
                        new CompensationCouponCommand("C1", 7L, Money.usd("5"), 404L, 0)),
                "PROMO_TEMPLATE_NOT_FOUND",
                "PROMO_TEMPLATE_NOT_FOUND.compensationTemplate",
                "Compensation coupon template not found.");
    }
}
