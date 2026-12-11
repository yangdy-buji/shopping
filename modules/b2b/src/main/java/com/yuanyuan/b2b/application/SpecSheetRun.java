package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ListingImportApi.ImportCounts;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetReport;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一次规格表导入的状态：在 {@link ImportRun} 之上加产品与底价的计数。 */
class SpecSheetRun extends ImportRun {

    final Set<String> seenKeys = new HashSet<>();
    int productsCreated;
    int tradeCreated;
    int tradeUpdated;
    int tradeUnchanged;

    SpecSheetRun(ImportOptions options, long op) {
        super(options, op);
    }

    SpecSheetReport sheetReport() {
        return new SpecSheetReport(
                new ImportCounts(created, updated, unchanged),
                productsCreated,
                new ImportCounts(tradeCreated, tradeUpdated, tradeUnchanged),
                new ImportCounts(catCreated, catUpdated, catUnchanged),
                List.copyOf(todos));
    }
}
