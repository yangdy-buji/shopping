package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ListingImportApi.ImportCounts;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportReport;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一次站点导入的状态：计数、待补清单、已见过的参考编号与 slug。 */
class ImportRun {

    final boolean dry;
    final boolean overwrite;
    final long op;
    final List<ImportTodo> todos = new ArrayList<>();
    int created;
    int updated;
    int unchanged;
    int catCreated;
    int catUpdated;
    int catUnchanged;
    int kbCreated;
    int kbUpdated;
    int kbUnchanged;
    final Set<String> seenRefs = new HashSet<>();
    final Set<String> seenSlugs = new HashSet<>();

    ImportRun(ImportOptions options, long op) {
        this.dry = options != null && options.dryRun();
        this.overwrite = options != null && options.overwriteManual();
        this.op = op;
    }

    ImportReport report() {
        return new ImportReport(
                created,
                updated,
                unchanged,
                List.copyOf(todos),
                new ImportCounts(catCreated, catUpdated, catUnchanged),
                new ImportCounts(kbCreated, kbUpdated, kbUnchanged));
    }

    void todo(String ref, String field, String code, String... args) {
        todos.add(new ImportTodo(ref, field, code, List.of(args)));
    }
}
