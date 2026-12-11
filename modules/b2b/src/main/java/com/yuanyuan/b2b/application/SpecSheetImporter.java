package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.SpecSheetImportApi;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetReport;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 规格表导入（{@link SpecSheetImportApi}）。与 {@link CatalogImporter} 同样不开大事务：类目一个事务，每个系列（展示商品 + 新建的变体产品 + 它们的底价）一个事务，
 * 已有产品的底价各自一个事务；出错只进待补清单。预演只读。
 *
 * <p>本类只管入口与编排：类目在 {@link SpecSheetCategories}、系列在 {@link SpecSheetListings}、内容校验在 {@link SpecSheetContents}、底价在 {@link
 * SpecSheetTrades}（iteration-5 #882）。
 */
@Service
class SpecSheetImporter implements SpecSheetImportApi {

    static final int MAX_LISTINGS = 200;

    private final SpecSheetCategories sheetCategories;
    private final SpecSheetListings sheetListings;

    SpecSheetImporter(SpecSheetCategories sheetCategories, SpecSheetListings sheetListings) {
        this.sheetCategories = sheetCategories;
        this.sheetListings = sheetListings;
    }

    @Override
    public SpecSheetReport importSheet(SpecSheetRequest request, ImportOptions options, long operatorId) {
        List<SheetListing> in = request == null ? List.of() : ImportTexts.list(request.listings());
        if (request == null || request.category() == null || in.size() > MAX_LISTINGS) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        SpecSheetRun run = new SpecSheetRun(options, operatorId);
        SpecSheetCategories.Cat cat = sheetCategories.category(run, request.category(), in);
        int sort = 0;
        for (SheetListing l : in) {
            sort++;
            if (cat == null) {
                run.todo(
                        ImportTexts.nz(l.refNo()),
                        "category",
                        "CATEGORY_SKIPPED",
                        ImportTexts.nz(request.category().slug()));
            } else {
                sheetListings.listing(run, l, cat);
            }
        }
        return run.sheetReport();
    }
}
