package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.BrandAuthStatus;
import com.yuanyuan.product.api.CatalogAdminApi.BrandAuthorizationView;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.OfferSellerApi.SubmitBrandAuthorizationCommand;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.CategoryService;
import com.yuanyuan.product.domain.offer.OfferRules;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.BrandAuthorizationMapper;
import com.yuanyuan.product.infrastructure.offer.BrandAuthorizationRow;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/** 已授权品牌清单（快速通道）：商家提交、运营审核、到期按读时判定（valid_to 早于今天即失效）。 */
@Service
public class BrandAuthorizationService {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final Set<String> AUTH_TYPES = Set.of("BRAND_OWNER", "AUTHORIZED_DEALER", "INVOICE");

    private final BrandAuthorizationMapper auths;
    private final CategoryService catalog;
    private final ProductSupport support;

    BrandAuthorizationService(BrandAuthorizationMapper auths, CategoryService catalog, ProductSupport support) {
        this.auths = auths;
        this.catalog = catalog;
        this.support = support;
    }

    /** 同一商家同一品牌一条记录：重新提交时回到 PENDING。 */
    @Transactional
    public long submit(long sellerId, SubmitBrandAuthorizationCommand cmd) {
        catalog.brand(cmd.brandId());
        ProductSupport.require(
                cmd.authType() != null && AUTH_TYPES.contains(cmd.authType()),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.unknownAuthType"));
        ProductSupport.require(
                cmd.evidence() != null && !cmd.evidence().isEmpty(),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.evidenceRequired"));
        LocalDateTime now = support.now();
        BrandAuthorizationRow r = auths.selectOne(new QueryWrapper<BrandAuthorizationRow>()
                .eq("seller_id", sellerId)
                .eq("brand_id", cmd.brandId()));
        boolean created = r == null;
        if (created) {
            r = new BrandAuthorizationRow();
            r.id = support.nextId();
            r.sellerId = sellerId;
            r.brandId = cmd.brandId();
            r.version = 0;
            r.createdAt = now;
        }
        r.authType = cmd.authType();
        r.evidence = support.write(cmd.evidence());
        r.validTo = cmd.validTo();
        r.status = BrandAuthStatus.PENDING.name();
        r.reviewerId = null;
        r.reviewNote = null;
        r.updatedAt = now;
        if (created) {
            auths.insert(r);
        } else {
            auths.update(
                    null,
                    new UpdateWrapper<BrandAuthorizationRow>()
                            .eq("id", r.id)
                            .set("auth_type", r.authType)
                            .set("evidence", r.evidence)
                            .set("valid_to", r.validTo)
                            .set("status", r.status)
                            .set("reviewer_id", null)
                            .set("review_note", null)
                            .set("version", r.version + 1)
                            .set("updated_at", now));
        }
        return r.id;
    }

    @Transactional
    public void review(long authId, boolean approve, String note, long reviewerId) {
        BrandAuthorizationRow r = auths.selectById(authId);
        if (r == null) {
            throw new BizException(ProductError.PRODUCT_BRAND_AUTH_NOT_FOUND);
        }
        if (!BrandAuthStatus.PENDING.name().equals(r.status)) {
            throw new BizException(ProductError.PRODUCT_ILLEGAL_STATE);
        }
        int n = auths.update(
                null,
                new UpdateWrapper<BrandAuthorizationRow>()
                        .eq("id", r.id)
                        .eq("version", r.version)
                        .set("status", (approve ? BrandAuthStatus.ACTIVE : BrandAuthStatus.REVOKED).name())
                        .set("reviewer_id", reviewerId)
                        .set("review_note", note)
                        .set("version", r.version + 1)
                        .set("updated_at", support.now()));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
    }

    /** 快速通道：产品 ACTIVE 且产品品牌在本商家已授权清单中（ACTIVE 且有效期内）→ APPROVED。 */
    public ContentReviewStatus initialReview(long sellerId, ProductRow product) {
        boolean authorized = false;
        if (product.brandId != null) {
            BrandAuthorizationRow r = auths.selectOne(new QueryWrapper<BrandAuthorizationRow>()
                    .eq("seller_id", sellerId)
                    .eq("brand_id", product.brandId));
            authorized = r != null
                    && OfferRules.authorizationEffective(BrandAuthStatus.valueOf(r.status), r.validTo, support.today());
        }
        return OfferRules.initialReview(ProductStatus.valueOf(product.status), authorized);
    }

    public PageResult<BrandAuthorizationView> list(BrandAuthStatus status, PageQuery page) {
        QueryWrapper<BrandAuthorizationRow> w = new QueryWrapper<>();
        LocalDate today = support.today();
        if (status == BrandAuthStatus.EXPIRED) {
            w.and(x ->
                    x.eq("status", "EXPIRED").or(y -> y.eq("status", "ACTIVE").lt("valid_to", today)));
        } else if (status == BrandAuthStatus.ACTIVE) {
            w.eq("status", "ACTIVE").and(x -> x.isNull("valid_to").or().ge("valid_to", today));
        } else if (status != null) {
            w.eq("status", status.name());
        }
        long total = auths.selectCount(w);
        List<BrandAuthorizationRow> rows =
                auths.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        Map<Long, String> names =
                catalog.brandNames(rows.stream().map(r -> r.brandId).toList());
        return PageResult.of(
                rows.stream()
                        .map(r -> new BrandAuthorizationView(
                                r.id,
                                r.sellerId,
                                r.brandId,
                                names.get(r.brandId),
                                r.authType,
                                support.readList(r.evidence, STRINGS),
                                r.validTo,
                                OfferRules.displayStatus(BrandAuthStatus.valueOf(r.status), r.validTo, today),
                                r.reviewNote,
                                ProductSupport.instant(r.createdAt)))
                        .toList(),
                total,
                page);
    }
}
