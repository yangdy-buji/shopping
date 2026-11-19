package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.math.BigDecimal;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 向供应商的索赔 supply_claim（S6 建草稿，S9 提交与跟踪）。claim_no 唯一（= 售后单号）。 */
@Repository
public class ClaimRepository {

    private final JdbcClient jdbc;

    public ClaimRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ClaimDraft(
            long id,
            String claimNo,
            long supplierId,
            long poId,
            String aftersaleNo,
            String type,
            String reasonCode,
            String lineItemsJson,
            BigDecimal requestedAmount,
            String currency) {}

    /** 插入草稿；claim_no 重复时什么也不做，返回是否新建。 */
    public boolean insertDraft(ClaimDraft c, Instant now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO supply_claim (id, claim_no, supplier_id, po_id, aftersale_no, type, reason_code,
                          line_items, status, requested_amount, currency, version, created_at, updated_at)
                        VALUES (:id, :no, :sup, :po, :as, :type, :reason, :lines, 'DRAFT', :amount, :cur, 0, :now, :now)""")
                        .param("id", c.id())
                        .param("no", c.claimNo())
                        .param("sup", c.supplierId())
                        .param("po", c.poId())
                        .param("as", c.aftersaleNo())
                        .param("type", c.type())
                        .param("reason", c.reasonCode())
                        .param("lines", c.lineItemsJson())
                        .param("amount", c.requestedAmount())
                        .param("cur", c.currency())
                        .param("now", utc(now))
                        .update()
                > 0;
    }
}
