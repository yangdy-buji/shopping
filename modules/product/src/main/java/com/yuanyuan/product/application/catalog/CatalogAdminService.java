package com.yuanyuan.product.application.catalog;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.BrandAuthStatus;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.application.offer.BrandAuthorizationService;
import com.yuanyuan.product.application.offer.OfferDeletionService;
import com.yuanyuan.product.application.offer.OfferQueries;
import com.yuanyuan.product.application.offer.OfferShelfService;
import java.util.List;
import org.springframework.stereotype.Service;

/** CatalogAdminApi 的实现：按子域委派（类目、产品库、提交审核、offer 审核与封禁）。 */
@Service
class CatalogAdminService implements CatalogAdminApi {

    private final CategoryService categories;
    private final FrontendCategoryService frontendCategories;
    private final ProductLibraryService library;
    private final SubmissionService submissions;
    private final OfferShelfService shelf;
    private final OfferQueries offerQueries;
    private final BrandAuthorizationService brandAuth;
    private final OfferDeletionService deletion;

    CatalogAdminService(
            CategoryService categories,
            FrontendCategoryService frontendCategories,
            ProductLibraryService library,
            SubmissionService submissions,
            OfferShelfService shelf,
            OfferQueries offerQueries,
            BrandAuthorizationService brandAuth,
            OfferDeletionService deletion) {
        this.categories = categories;
        this.frontendCategories = frontendCategories;
        this.library = library;
        this.submissions = submissions;
        this.shelf = shelf;
        this.offerQueries = offerQueries;
        this.brandAuth = brandAuth;
        this.deletion = deletion;
    }

    @Override
    public long saveCategory(SaveCategoryCommand cmd) {
        return categories.saveCategory(cmd);
    }

    @Override
    public void disableCategory(long categoryId) {
        categories.disableCategory(categoryId);
    }

    @Override
    public void deleteCategory(long categoryId) {
        categories.deleteCategory(categoryId);
    }

    @Override
    public long saveAttribute(SaveAttributeCommand cmd) {
        return categories.saveAttribute(cmd);
    }

    @Override
    public void saveCategoryTemplate(long categoryId, List<CategoryAttrItem> items) {
        categories.saveCategoryTemplate(categoryId, items);
    }

    @Override
    public long saveBrand(SaveBrandCommand cmd) {
        return categories.saveBrand(cmd);
    }

    @Override
    public long saveFrontendCategory(SaveFrontendCategoryCommand cmd) {
        return frontendCategories.saveFrontendCategory(cmd);
    }

    @Override
    public void bindFrontendCategory(long frontendCategoryId, List<Long> leafCategoryIds) {
        frontendCategories.bindFrontendCategory(frontendCategoryId, leafCategoryIds);
    }

    @Override
    public void deleteFrontendCategory(long frontendCategoryId) {
        frontendCategories.deleteFrontendCategory(frontendCategoryId);
    }

    @Override
    public long saveFamily(SaveFamilyCommand cmd) {
        return library.saveFamily(cmd);
    }

    @Override
    public SaveProductResult saveProduct(SaveProductCommand cmd) {
        return library.saveProduct(cmd);
    }

    @Override
    public void retireProduct(long productId, String reason, long operatorId) {
        library.retireProduct(productId, reason, operatorId);
    }

    @Override
    public void deleteProduct(long productId, long operatorId) {
        deletion.deleteProduct(productId, operatorId);
    }

    @Override
    public void blockProduct(long productId, String reason, long operatorId) {
        library.blockProduct(productId, reason, operatorId);
    }

    @Override
    public void reviewBrandAuthorization(long authId, boolean approve, String note, long reviewerId) {
        brandAuth.review(authId, approve, note, reviewerId);
    }

    @Override
    public void reviewOfferContent(long offerId, boolean approve, String note, long reviewerId) {
        shelf.reviewContent(offerId, approve, note);
    }

    @Override
    public PageResult<SubmissionView> listSubmissions(SubmissionQuery q, PageQuery page) {
        return submissions.list(q, page);
    }

    @Override
    public ReviewResult reviewSubmission(ReviewSubmissionCommand cmd) {
        return submissions.review(cmd);
    }

    @Override
    public BatchResult banOffers(List<Long> offerIds, String reason, long operatorId) {
        return shelf.ban(offerIds, reason);
    }

    @Override
    public BatchResult unbanOffers(List<Long> offerIds, long operatorId) {
        return shelf.unban(offerIds);
    }

    @Override
    public PageResult<OfferListItemView> searchAllOffers(OfferQuery query, PageQuery page) {
        return offerQueries.search(query, page);
    }

    @Override
    public List<CategoryNode> getCategoryTree() {
        return categories.getCategoryTree();
    }

    @Override
    public List<AttributeView> listAttributes() {
        return categories.listAttributes();
    }

    @Override
    public List<BrandView> listBrands() {
        return categories.listBrands();
    }

    @Override
    public List<FrontendCategoryAdminNode> getFrontendCategoryTreeForAdmin() {
        return frontendCategories.getFrontendCategoryTreeForAdmin();
    }

    @Override
    public PageResult<FamilyView> searchFamilies(FamilyQuery query, PageQuery page) {
        return library.searchFamilies(query, page);
    }

    @Override
    public FamilyView getFamily(long familyId) {
        return library.getFamily(familyId);
    }

    @Override
    public PageResult<ProductSummaryView> searchProducts(ProductQuery query, PageQuery page) {
        return library.searchProducts(query, page);
    }

    @Override
    public ProductAdminView getProduct(long productId) {
        return library.getProduct(productId);
    }

    @Override
    public SubmissionView getSubmission(long submissionId) {
        return submissions.get(submissionId);
    }

    @Override
    public PageResult<BrandAuthorizationView> listBrandAuthorizations(BrandAuthStatus status, PageQuery page) {
        return brandAuth.list(status, page);
    }
}
