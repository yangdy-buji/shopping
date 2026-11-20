package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckRequest;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionQuery;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.OfferPricesView;
import com.yuanyuan.product.api.PriceSellerApi.PriceChangeResult;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import java.util.List;
import org.springframework.stereotype.Component;

/** {@link ListingGateways} 的实现：逐个转调各模块的 api。 */
@Component
class ApiListingGateways implements ListingGateways {

    private final SourceCatalogApi catalog;
    private final SupplierAdminApi suppliers;
    private final BindingApi bindings;
    private final AssetApi assets;
    private final ContentGuardApi guard;
    private final ListingProtocolApi listing;
    private final PriceSellerApi prices;
    private final OfferSellerApi offers;

    ApiListingGateways(
            SourceCatalogApi catalog,
            SupplierAdminApi suppliers,
            BindingApi bindings,
            AssetApi assets,
            ContentGuardApi guard,
            ListingProtocolApi listing,
            PriceSellerApi prices,
            OfferSellerApi offers) {
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.bindings = bindings;
        this.assets = assets;
        this.guard = guard;
        this.listing = listing;
        this.prices = prices;
        this.offers = offers;
    }

    @Override
    public SourceProductView importSource(long supplierId, String extProductId, long operatorId) {
        return catalog.importFromCatalog(supplierId, extProductId, operatorId);
    }

    @Override
    public SourceProductView sourceProduct(long sourceProductId) {
        return catalog.getProduct(sourceProductId);
    }

    @Override
    public void approveSource(long sourceProductId, long operatorId) {
        catalog.approve(sourceProductId, operatorId);
    }

    @Override
    public void markSourceListed(long sourceProductId, long operatorId) {
        catalog.markListed(sourceProductId, operatorId);
    }

    @Override
    public SupplierView supplier(long supplierId) {
        return suppliers.getSupplier(supplierId);
    }

    @Override
    public AssetView registerAsset(RegisterAssetCommand cmd) {
        return assets.register(cmd);
    }

    @Override
    public UsableResult bindAssets(String refId, List<Long> assetIds) {
        return assets.bindUsage(AssetApi.REF_LISTING, refId, assetIds, LicenseScope.SITE);
    }

    @Override
    public ContentCheckResult checkContent(String text) {
        return guard.check(new ContentCheckRequest(text, LicenseScope.SITE, List.of(), "en"));
    }

    @Override
    public ListingSpec spec(long categoryId) {
        return listing.getSpec(categoryId, null);
    }

    @Override
    public List<SubmissionView> submissions(ListingCaller caller, String externalRef) {
        return listing.listSubmissions(
                        caller, new SubmissionQuery(externalRef, null, null, null), new PageQuery(1, 100))
                .items();
    }

    @Override
    public SubmissionView submit(ListingCaller caller, String markdown) {
        return listing.submit(caller, markdown);
    }

    @Override
    public SubmissionView submission(ListingCaller caller, String submissionNo) {
        return listing.getSubmission(caller, submissionNo);
    }

    @Override
    public BindingView bind(BindCommand cmd) {
        return bindings.bind(cmd);
    }

    @Override
    public List<BindingView> bindings(long offerId) {
        return bindings.listByOffer(offerId);
    }

    @Override
    public PriceChangeResult changePrice(ChangePriceCommand cmd) {
        return prices.changePrices(SELLER_ID, cmd);
    }

    @Override
    public PriceChangeResult confirmPrice(String requestId, long operatorId) {
        return prices.confirmChanges(SELLER_ID, requestId, operatorId);
    }

    @Override
    public OfferPricesView offerPrices(long offerId) {
        return prices.getOfferPrices(SELLER_ID, offerId);
    }

    @Override
    public BatchResult onShelf(long offerId) {
        return offers.onShelf(SELLER_ID, List.of(offerId));
    }
}
