package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_import_item：导入器记下的“上次导入写入内容的哈希”与已上传图片的对象键。 */
@Repository
public class ImportItemRepository {

    public static final String LISTING = "LISTING";
    public static final String CATEGORY = "CATEGORY";
    public static final String KB = "KB";
    public static final String IMAGE = "IMAGE";

    private final JdbcClient jdbc;

    public ImportItemRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> hash(String type, String key) {
        return jdbc.sql("SELECT content_hash FROM b2b_import_item WHERE item_type = ? AND item_key = ?")
                .params(type, key)
                .query(String.class)
                .optional();
    }

    /** 不存在就写入，存在就更新（并发的两次导入写同一条不冲突）。 */
    public void upsert(String type, String key, String hash, String objectKey, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_import_item (item_type, item_key, content_hash, object_key, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE content_hash = VALUES(content_hash),"
                        + " object_key = VALUES(object_key), updated_at = VALUES(updated_at)")
                .params(type, key, hash, objectKey, now, now)
                .update();
    }

    /**
     * 锁住“后台类目树”哨兵行（写入即持有行锁到事务结束）：建后台类目前先调它，并发的导入在这里排队。须在事务内、先于读类目树。
     */
    public void lockCategoryTree(LocalDateTime now) {
        upsert("LOCK", "category-tree", "0".repeat(64), null, now);
    }

    /** 图片 sha256 → 对象键。 */
    public Map<String, String> images(Collection<String> sha256s) {
        Map<String, String> out = new HashMap<>();
        if (sha256s.isEmpty()) {
            return out;
        }
        String in = String.join(",", sha256s.stream().map(s -> "?").toList());
        List<Object> params = List.copyOf(sha256s);
        jdbc.sql("SELECT item_key, object_key FROM b2b_import_item WHERE item_type = 'IMAGE' AND item_key IN (" + in
                        + ") AND object_key IS NOT NULL")
                .params(params)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2)))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }
}
