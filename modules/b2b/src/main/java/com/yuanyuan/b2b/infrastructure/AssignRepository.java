package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_assign_rule 与 b2b_sales_rotation。 */
@Repository("b2bAssignRepository")
public class AssignRepository {

    /** 轮转表里的锁行（迁移预置）。 */
    private static final long LOCK_ROW = 0L;

    private final JdbcClient jdbc;

    public AssignRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Long> ruleStaff(long categoryId) {
        return jdbc.sql("SELECT staff_id FROM b2b_assign_rule WHERE category_id = ?")
                .param(categoryId)
                .query(Long.class)
                .optional();
    }

    /** 全部规则：类目 → 员工。 */
    public Map<Long, Long> rules() {
        Map<Long, Long> out = new HashMap<>();
        jdbc.sql("SELECT category_id, staff_id FROM b2b_assign_rule")
                .query((rs, n) -> Map.entry(rs.getLong(1), rs.getLong(2)))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    public void saveRule(long categoryId, long staffId, long operatorId, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_assign_rule (category_id, staff_id, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE staff_id = VALUES(staff_id),"
                        + " updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)")
                .params(categoryId, staffId, operatorId, now, now)
                .update();
    }

    public void removeRule(long categoryId) {
        jdbc.sql("DELETE FROM b2b_assign_rule WHERE category_id = ?")
                .param(categoryId)
                .update();
    }

    /** 串行化轮转：锁住锁行直到调用方事务结束。锁行不存在即数据损坏。 */
    public void lockRotation() {
        jdbc.sql("SELECT staff_id FROM b2b_sales_rotation WHERE staff_id = ? FOR UPDATE")
                .param(LOCK_ROW)
                .query(Long.class)
                .single();
    }

    /** 各人最近一次轮到的时间（当前读，调用方已 {@link #lockRotation}）；没轮到过的不在里面。 */
    public Map<Long, LocalDateTime> lastAssigned(Collection<Long> staffIds) {
        Map<Long, LocalDateTime> out = new HashMap<>();
        if (!staffIds.isEmpty()) {
            jdbc.sql("SELECT staff_id, last_assigned_at FROM b2b_sales_rotation WHERE staff_id IN (:ids)"
                            + " ORDER BY staff_id FOR UPDATE")
                    .param("ids", staffIds)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getObject(2, LocalDateTime.class)))
                    .list()
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    public void assigned(long staffId, LocalDateTime at) {
        jdbc.sql("INSERT INTO b2b_sales_rotation (staff_id, last_assigned_at) VALUES (?, ?)"
                        + " ON DUPLICATE KEY UPDATE last_assigned_at = VALUES(last_assigned_at)")
                .params(staffId, at)
                .update();
    }
}
