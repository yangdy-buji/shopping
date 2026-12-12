package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductsCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.CreatedWithProducts;
import com.yuanyuan.b2b.api.ListingAdminApi.NewVariantProduct;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetProduct;
import com.yuanyuan.b2b.api.VariantItem;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository.TradeRow;
import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 规格表导入的系列部分：展示商品与新建的变体产品、底价在一个事务里。 */
@Component
class SpecSheetListings {

    private static final Logger log = LoggerFactory.getLogger(SpecSheetListings.class);

    private final ListingAdminApi listings;
    private final ListingRepository listingRepo;
    private final ImportItemRepository items;
    private final ProductTradeRepository trades;
    private final TransactionTemplate tx;
    private final ImportRecords records;
    private final SpecSheetContents contents;
    private final SpecSheetTrades sheetTrades;

    SpecSheetListings(
            ListingAdminApi listings,
            ListingRepository listingRepo,
            ImportItemRepository items,
            ProductTradeRepository trades,
            PlatformTransactionManager txManager,
            ImportRecords records,
            SpecSheetContents contents,
            SpecSheetTrades sheetTrades) {
        this.listings = listings;
        this.listingRepo = listingRepo;
        this.items = items;
        this.trades = trades;
        this.tx = new TransactionTemplate(txManager);
        this.records = records;
        this.contents = contents;
        this.sheetTrades = sheetTrades;
    }

    void listing(SpecSheetRun run, SheetListing l, SpecSheetCategories.Cat cat) {
        String ref = ImportTexts.strip(l.refNo());
        SpecSheetContents.Prepared prep = contents.prepare(run, l, ref);
        if (prep == null) {
            return;
        }
        if (!run.seenRefs.add(ref) || !run.seenSlugs.add(prep.slug())) {
            run.todo(ref, "slug", "DUPLICATE_REF_OR_SLUG");
            return;
        }
        try {
            Optional<Long> existingId = listingRepo.findIdByRef(ref);
            if (existingId.isEmpty()) {
                createListing(run, l, ref, prep, cat);
            } else {
                updateListing(run, l, ref, prep, cat, existingId.get());
            }
        } catch (BizException e) {
            run.todo(ref, ImportTexts.fieldOf(e), "FAILED", e.code());
        } catch (RuntimeException e) {
            log.warn("spec-sheet listing {} failed", ref, e);
            run.todo(ref, "error", "INTERNAL_ERROR");
        }
    }

    void createListing(
            SpecSheetRun run,
            SheetListing l,
            String ref,
            SpecSheetContents.Prepared prep,
            SpecSheetCategories.Cat cat) {
        if (listingRepo.findIdBySlug(prep.slug()).isPresent()) {
            run.todo(ref, "slug", "SLUG_TAKEN", prep.slug());
            return;
        }
        for (SheetProduct p : prep.products()) {
            if (trades.findBySourceKey(p.key().strip()).isPresent()) {
                run.todo(ref, "products", "PRODUCT_KEY_ELSEWHERE", p.key());
                return;
            }
        }
        if (cat.id() > 0 && cat.leafId() == null) {
            run.todo(ref, "backendCategory", "CATEGORY_NOT_BOUND");
            return;
        }
        if (run.dry) {
            run.created++;
            run.productsCreated += prep.products().size();
            run.tradeCreated += prep.products().size();
            return;
        }
        tx.executeWithoutResult(st -> {
            CreatedWithProducts out = listings.createWithProducts(new CreateListingWithProductsCommand(
                    "spec-" + ref,
                    cat.leafId(),
                    ImportTexts.strip(l.familyNameEn()),
                    newProducts(prep.products()),
                    new SaveListingCommand(
                            null,
                            null,
                            0,
                            List.of(),
                            ref,
                            prep.slug(),
                            cat.id(),
                            l.sort(),
                            prep.content(),
                            prep.media(),
                            run.op)));
            for (int i = 0; i < prep.products().size(); i++) {
                sheetTrades.writeTrade(
                        run, out.productIds().get(i), prep.products().get(i));
            }
            recordListing(ref, out.listingId(), l);
        });
        run.created++;
        run.productsCreated += prep.products().size();
        run.tradeCreated += prep.products().size();
    }

    /**
     * 按规格表更新已有展示商品：产品键已属于别的展示商品记 PRODUCT_KEY_ELSEWHERE 并跳过，库里没有的产品键作为新增变体产品。
     * 内容哈希与库里一致记为未变（补记导入记录）；库里被人工改过（与上次导入哈希不同）且未选覆盖记 MANUAL_LISTING，否则沿用库里 slug 保存新内容。
     * 非试运行时一个事务里先建缺的变体产品并写贸易信息（人工改过的也照建），试运行只计数；最后核对已有产品的贸易信息。
     */
    void updateListing(
            SpecSheetRun run,
            SheetListing l,
            String ref,
            SpecSheetContents.Prepared prep,
            SpecSheetCategories.Cat cat,
            long listingId) {
        B2bListingView view = listings.get(listingId);
        Map<String, Long> ids = new HashMap<>();
        List<SheetProduct> missing = new ArrayList<>();
        for (SheetProduct p : prep.products()) {
            Optional<TradeRow> row = trades.findBySourceKey(p.key().strip());
            if (row.isEmpty()) {
                missing.add(p);
            } else if (!view.productIds().contains(row.get().productId())) {
                run.todo(ref, "products", "PRODUCT_KEY_ELSEWHERE", p.key());
                return;
            } else {
                ids.put(p.key().strip(), row.get().productId());
            }
        }
        String current =
                ImportHashes.listingHash(view.refNo(), view.categoryId(), view.sort(), view.content(), view.media());
        String recorded = items.hash(ImportItemRepository.LISTING, ref).orElse(null);
        boolean manual = !current.equals(recorded) && !run.overwrite;
        long catId = cat.id() > 0 ? cat.id() : view.categoryId();
        if (run.dry) {
            run.productsCreated += missing.size();
            run.tradeCreated += missing.size();
            String fresh = ImportHashes.listingHash(ref, catId, l.sort(), filled(prep, ids), prep.media());
            count(run, current.equals(fresh), manual, ref);
            sheetTrades.existingTrades(run, ref, prep.products(), ids);
            return;
        }
        Boolean same = tx.execute(st -> {
            if (!missing.isEmpty()) {
                List<Long> added = listings.addVariantProducts(listingId, newProducts(missing), run.op);
                for (int i = 0; i < missing.size(); i++) {
                    ids.put(missing.get(i).key().strip(), added.get(i));
                    sheetTrades.writeTrade(run, added.get(i), missing.get(i));
                }
            }
            ListingContent content = filled(prep, ids);
            String fresh = ImportHashes.listingHash(ref, catId, l.sort(), content, prep.media());
            if (current.equals(fresh)) {
                if (!fresh.equals(recorded)) {
                    recordListing(ref, listingId, l);
                }
                return true;
            }
            if (manual) {
                return false;
            }
            B2bListingView now = listings.get(listingId);
            // slug 沿用库里的
            listings.save(new SaveListingCommand(
                    now.id(),
                    now.version(),
                    now.familyId(),
                    now.productIds(),
                    ref,
                    now.slug(),
                    catId,
                    l.sort(),
                    content,
                    prep.media(),
                    run.op));
            recordListing(ref, listingId, l);
            return false;
        });
        run.productsCreated += missing.size();
        run.tradeCreated += missing.size();
        count(run, Boolean.TRUE.equals(same), manual, ref);
        List<SheetProduct> old =
                prep.products().stream().filter(p -> !missing.contains(p)).toList();
        sheetTrades.existingTrades(run, ref, old, ids);
    }

    void count(SpecSheetRun run, boolean same, boolean manual, String ref) {
        if (same) {
            run.unchanged++;
        } else if (manual) {
            run.todo(ref, "manual", "MANUAL_LISTING");
        } else {
            run.updated++;
        }
    }

    void recordListing(String ref, long listingId, SheetListing l) {
        B2bListingView v = listings.get(listingId);
        items.upsert(
                ImportItemRepository.LISTING,
                ref,
                ImportHashes.listingHash(v.refNo(), v.categoryId(), v.sort(), v.content(), v.media()),
                null,
                records.now());
        ImportTexts.list(l.media()).forEach(records::recordImage);
        ImportTexts.list(l.detailImages()).forEach(records::recordImage);
        ImportTexts.list(l.products()).forEach(p -> records.recordImage(p.image()));
    }

    private static ListingContent filled(SpecSheetContents.Prepared prep, Map<String, Long> ids) {
        List<VariantItem> out = new ArrayList<>();
        for (int i = 0; i < prep.products().size(); i++) {
            VariantItem v = prep.content().variants().get(i);
            out.add(new VariantItem(ids.get(prep.products().get(i).key().strip()), v.name(), v.code(), v.imageKey()));
        }
        return prep.content().withVariants(out);
    }

    private static List<NewVariantProduct> newProducts(List<SheetProduct> products) {
        return products.stream()
                .map(p -> new NewVariantProduct(
                        p.key().strip(),
                        ImportTexts.blank(p.titleEn())
                                ? p.variantName().en().strip()
                                : p.titleEn().strip(),
                        ImportTexts.blank(p.gtin()) ? null : p.gtin().strip(),
                        p.variantName().en().strip(),
                        p.weightLb(),
                        p.netValue(),
                        p.netUnit(),
                        p.image() == null ? null : p.image().key()))
                .toList();
    }
}
