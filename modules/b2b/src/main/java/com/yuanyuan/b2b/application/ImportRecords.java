package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 导入记录（b2b_import_item）的写入，站点导入与规格表导入共用。 */
@Component
class ImportRecords {

    static final java.util.regex.Pattern SHA256 = java.util.regex.Pattern.compile("[0-9a-f]{64}");

    private final ImportItemRepository items;
    private final TransactionTemplate tx;
    private final Clock clock;

    ImportRecords(ImportItemRepository items, PlatformTransactionManager txManager, Clock clock) {
        this.items = items;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    /** 记下“这个内容哈希已经上传为这个对象键”，重跑时脚本据此跳过上传。 */
    void recordImage(ImportImage i) {
        if (validImage(i)) {
            items.upsert(
                    ImportItemRepository.IMAGE, i.sha256().strip(), i.sha256().strip(), i.key(), now());
        }
    }

    /** 内容没变但导入记录不同（人工改成了一样的、或记录丢了）：补记录，不算改动。 */
    void recordIfDifferent(ImportRun run, String type, String key, String recorded, String hash) {
        if (!run.dry && !hash.equals(recorded)) {
            tx.executeWithoutResult(st -> items.upsert(type, key, hash, null, now()));
        }
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 图片的内容哈希与对象键都合法。 */
    static boolean validImage(ImportImage i) {
        return i != null
                && MediaKeys.valid(i.key())
                && i.sha256() != null
                && SHA256.matcher(i.sha256()).matches();
    }
}
