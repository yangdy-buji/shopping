package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi.KbArticleView;
import com.yuanyuan.b2b.api.KbAdminApi.SaveKbDraftCommand;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTradeInfo;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 站点导入的知识库部分：交易说明与常见问题，一篇一个事务。规则见 {@link CatalogImporter}。 */
@Component
class KbImporter {

    private static final Logger log = LoggerFactory.getLogger(KbImporter.class);

    static final int MAX_FAQ = 100;

    /** 站点知识库文章的标题与排序：与站点自带的快照生成脚本（scripts/make-fixture.mjs）一致，栏目名不在 trade_info 里。 */
    private static final Bilingual NOTE_TITLE = new Bilingual("Product page note", "商品页说明");

    private static final Bilingual PACK_TITLE = new Bilingual("Packaging & shipping", "包装与运输");
    private static final Bilingual TERMS_TITLE = new Bilingual("Trade terms", "交易条款");
    private static final Bilingual FLOW_TITLE = new Bilingual("How ordering works", "下单流程");

    private final KbAdminApi kb;
    private final ImportItemRepository items;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final ImportRecords records;

    KbImporter(
            KbAdminApi kb,
            ImportItemRepository items,
            B2bSettings settings,
            PlatformTransactionManager txManager,
            ImportRecords records) {
        this.kb = kb;
        this.items = items;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.records = records;
    }

    record KbDraft(String code, KbCategory category, int sort, Bilingual title, Bilingual body) {}

    void importKnowledgeBase(ImportRun run, ImportTradeInfo t) {
        Map<String, KbArticleView> existing = new HashMap<>();
        kb.list(null).forEach(a -> existing.put(a.code(), a));
        List<KbDraft> drafts = new ArrayList<>();
        addKb(drafts, "site-note", KbCategory.COMPANY, 1, NOTE_TITLE, new Bilingual(t.noteEn(), t.noteZh()));
        addKb(drafts, "site-packaging", KbCategory.PACKAGING, 2, PACK_TITLE, lines(t.packEn(), t.packZh()));
        addKb(drafts, "site-terms", KbCategory.TERMS, 3, TERMS_TITLE, lines(t.termsEn(), t.termsZh()));
        addKb(drafts, "site-flow", KbCategory.PROCESS, 4, FLOW_TITLE, lines(t.flowEn(), t.flowZh()));
        List<List<String>> faqEn = ImportTexts.list(t.faqEn());
        List<List<String>> faqZh = ImportTexts.list(t.faqZh());
        if (faqEn.size() != faqZh.size() || faqEn.size() > MAX_FAQ) {
            run.todo(
                    "faq",
                    "kb",
                    "FAQ_COUNT",
                    String.valueOf(faqEn.size()),
                    String.valueOf(faqZh.size()),
                    String.valueOf(MAX_FAQ));
        } else {
            for (int i = 0; i < faqEn.size(); i++) {
                List<String> e = ImportTexts.list(faqEn.get(i));
                List<String> z = ImportTexts.list(faqZh.get(i));
                String code = "faq-" + (i + 1);
                if (e.size() != 2 || z.size() != 2) {
                    run.todo(code, "kb", "FAQ_SHAPE");
                    continue;
                }
                addKb(
                        drafts,
                        code,
                        KbCategory.FAQ,
                        i + 1,
                        new Bilingual(e.get(0), z.get(0)),
                        new Bilingual(e.get(1), z.get(1)));
            }
        }
        for (KbDraft d : drafts) {
            importArticle(run, d, existing.get(d.code()));
        }
    }

    void addKb(List<KbDraft> out, String code, KbCategory category, int sort, Bilingual title, Bilingual body) {
        Bilingual b = new Bilingual(ImportTexts.strip(body.en()), ImportTexts.strip(body.zh()));
        if (b.en().isEmpty() && b.zh().isEmpty()) {
            return;
        }
        out.add(new KbDraft(
                code, category, sort, new Bilingual(ImportTexts.strip(title.en()), ImportTexts.strip(title.zh())), b));
    }

    Bilingual lines(List<String> en, List<String> zh) {
        return new Bilingual(String.join("\n", ImportTexts.clean(en)), String.join("\n", ImportTexts.clean(zh)));
    }

    void importArticle(ImportRun run, KbDraft d, KbArticleView ex) {
        List<String> hits = BlockedTerms.hits(
                settings.blockedTerms(),
                List.of(d.title().en(), d.title().zh(), d.body().en(), d.body().zh()));
        if (!hits.isEmpty()) {
            run.todo(d.code(), "kb", "KB_BLOCKED", String.join(", ", hits));
            return;
        }
        String hash = ImportHashes.kbHash(d.category(), d.sort(), d.title(), d.body());
        try {
            if (ex == null) {
                run.kbCreated++;
                if (!run.dry) {
                    tx.executeWithoutResult(st -> {
                        kb.saveDraft(new SaveKbDraftCommand(
                                null, d.code(), d.category(), d.sort(), d.title(), d.body(), run.op));
                        items.upsert(ImportItemRepository.KB, d.code(), hash, null, records.now());
                    });
                }
                return;
            }
            var latest = ex.latest();
            String current =
                    latest == null ? "" : ImportHashes.kbHash(ex.category(), ex.sort(), latest.title(), latest.body());
            String recorded = items.hash(ImportItemRepository.KB, d.code()).orElse(null);
            if (current.equals(hash)) {
                run.kbUnchanged++;
                records.recordIfDifferent(run, ImportItemRepository.KB, d.code(), recorded, hash);
                return;
            }
            if (!current.equals(recorded) && !run.overwrite) {
                run.todo(d.code(), "manual", "MANUAL_KB");
                return;
            }
            run.kbUpdated++;
            if (!run.dry) {
                tx.executeWithoutResult(st -> {
                    kb.saveDraft(new SaveKbDraftCommand(
                            ex.id(), d.code(), d.category(), d.sort(), d.title(), d.body(), run.op));
                    items.upsert(ImportItemRepository.KB, d.code(), hash, null, records.now());
                });
            }
        } catch (BizException e) {
            run.todo(d.code(), "kb", "FAILED", e.code());
        } catch (RuntimeException e) {
            log.warn("import kb article {} failed", d.code(), e);
            run.todo(d.code(), "error", "INTERNAL_ERROR");
        }
    }
}
