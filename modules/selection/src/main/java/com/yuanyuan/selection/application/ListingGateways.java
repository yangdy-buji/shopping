package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.OfferPricesView;
import com.yuanyuan.product.api.PriceSellerApi.PriceChangeResult;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import java.util.List;

/**
 * 一键上架调用其他模块的全部入口（平台 SPI 计划 X3）：每个方法只转调一个 api（供应链、素材库与内容红线、发品协议、价格、上下架），
 * 不加逻辑；流程的幂等与续传在 {@link ListingFlow}。单独成接口是为了测试能逐个注入失败（调用前抛、调用成功后抛）。
 * 一期自营：卖家固定为 1。
 */
public interface ListingGateways {

    long SELLER_ID = 1L;

    /** ① 按外部商品 id 经目录端口登记货源（供应链按（供应商, 外部 id）幂等，已有则更新）。 */
    SourceProductView importSource(long supplierId, String extProductId, long operatorId);

    SourceProductView sourceProduct(long sourceProductId);

    void approveSource(long sourceProductId, long operatorId);

    void markSourceListed(long sourceProductId, long operatorId);

    SupplierView supplier(long supplierId);

    /** ② 素材登记（按地址幂等）。 */
    AssetView registerAsset(RegisterAssetCommand cmd);

    /** ② 校验站内授权并登记引用（refType = LISTING，refId = 决策 id）。 */
    UsableResult bindAssets(String refId, List<Long> assetIds);

    /** ③ 文案内容红线检查。 */
    ContentCheckResult checkContent(String text);

    ListingSpec spec(long categoryId);

    /** ③ 同一 externalRef 已有的提交（续传时找回已提交但没记下的提交）。 */
    List<SubmissionView> submissions(ListingCaller caller, String externalRef);

    SubmissionView submit(ListingCaller caller, String markdown);

    /** ④ 提交当前状态（等审核）。 */
    SubmissionView submission(ListingCaller caller, String submissionNo);

    /** ⑤ */
    BindingView bind(BindCommand cmd);

    List<BindingView> bindings(long offerId);

    /** ⑥ */
    PriceChangeResult changePrice(ChangePriceCommand cmd);

    PriceChangeResult confirmPrice(String requestId, long operatorId);

    OfferPricesView offerPrices(long offerId);

    /** ⑦ */
    BatchResult onShelf(long offerId);
}
