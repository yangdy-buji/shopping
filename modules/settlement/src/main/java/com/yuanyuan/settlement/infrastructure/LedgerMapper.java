package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 账本：凭证 uk_source_event 幂等（INSERT IGNORE 影响 0 行即已记过），分录只追加。 */
@Mapper
public interface LedgerMapper {

    @Insert(
            "INSERT IGNORE INTO ledger_journal (id, journal_no, biz_type, biz_no, source_event_id, reversal_of_journal_no,"
                    + " occurred_at, created_at) VALUES (#{id}, #{journalNo}, #{bizType}, #{bizNo}, #{sourceEventId}, '',"
                    + " #{occurredAt}, #{now})")
    int insertJournalIgnore(
            @Param("id") long id,
            @Param("journalNo") String journalNo,
            @Param("bizType") String bizType,
            @Param("bizNo") String bizNo,
            @Param("sourceEventId") String sourceEventId,
            @Param("occurredAt") LocalDateTime occurredAt,
            @Param("now") LocalDateTime now);

    @Insert("INSERT INTO ledger_posting (id, journal_no, account_code, direction, amount, currency) VALUES (#{id},"
            + " #{journalNo}, #{account}, #{direction}, #{amount}, #{currency})")
    int insertPosting(
            @Param("id") long id,
            @Param("journalNo") String journalNo,
            @Param("account") String account,
            @Param("direction") String direction,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency);

    @Select({
        "<script>SELECT * FROM ledger_journal WHERE biz_no = #{bizNo}",
        "<if test='bizType != null'> AND biz_type = #{bizType}</if>",
        " ORDER BY occurred_at, id LIMIT 500</script>"
    })
    List<JournalRow> journalsByBiz(@Param("bizType") String bizType, @Param("bizNo") String bizNo);

    @Select({
        "<script>SELECT * FROM ledger_posting WHERE journal_no IN",
        "<foreach collection='nos' item='n' open='(' separator=',' close=')'>#{n}</foreach>",
        " ORDER BY id</script>"
    })
    List<PostingRow> postingsOf(@Param("nos") List<String> journalNos);

    /** 截至时点的科目累计借贷（同模块表 join）。 */
    @Select({
        "<script>SELECT p.account_code, p.currency,",
        " SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE 0 END) AS debit,",
        " SUM(CASE WHEN p.direction = 'C' THEN p.amount ELSE 0 END) AS credit",
        " FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no",
        " WHERE j.occurred_at &lt;= #{asOf}",
        "<if test='prefix != null'> AND p.account_code LIKE CONCAT(#{prefix}, '%')</if>",
        " GROUP BY p.account_code, p.currency ORDER BY p.account_code</script>"
    })
    List<BalanceRow> balances(@Param("asOf") LocalDateTime asOf, @Param("prefix") String prefix);

    /** 时间区间 [from, to) 内的科目发生额。 */
    @Select("SELECT p.account_code, p.currency, SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE 0 END) AS debit,"
            + " SUM(CASE WHEN p.direction = 'C' THEN p.amount ELSE 0 END) AS credit FROM ledger_posting p"
            + " JOIN ledger_journal j ON j.journal_no = p.journal_no WHERE j.occurred_at >= #{from} AND j.occurred_at < #{to}"
            + " GROUP BY p.account_code, p.currency ORDER BY p.account_code")
    List<BalanceRow> movements(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    class JournalRow {
        public Long id;
        public String journalNo;
        public String bizType;
        public String bizNo;
        public String sourceEventId;
        public String reversalOfJournalNo;
        public LocalDateTime occurredAt;
        public LocalDateTime createdAt;
    }

    class PostingRow {
        public Long id;
        public String journalNo;
        public String accountCode;
        public String direction;
        public BigDecimal amount;
        public String currency;
    }

    class BalanceRow {
        public String accountCode;
        public String currency;
        public BigDecimal debit;
        public BigDecimal credit;
    }
}
