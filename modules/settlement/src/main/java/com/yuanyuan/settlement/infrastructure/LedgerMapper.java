package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 账本：凭证 uk_source_event 幂等（INSERT IGNORE 影响 0 行即已记过），分录只追加。 */
@Mapper
public interface LedgerMapper {

    @Insert("INSERT IGNORE INTO ledger_journal (id, journal_no, biz_type, biz_no, biz_code, source_event_id,"
            + " reversal_of_journal_no, occurred_at, created_at) VALUES (#{id}, #{journalNo}, #{bizType}, #{bizNo},"
            + " #{bizCode}, #{sourceEventId}, '', #{occurredAt}, #{now})")
    int insertJournalIgnore(
            @Param("id") long id,
            @Param("journalNo") String journalNo,
            @Param("bizType") String bizType,
            @Param("bizNo") String bizNo,
            @Param("bizCode") String bizCode,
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

    /**
     * 回填用（平台 SPI 计划 A6）：id 大于游标、biz_code 为空串的凭证，按 id 升序取一批（id、biz_no）。
     * 与订单无关的凭证（业务号不是订单号）也会扫到，交易接口查不到即不写，下次从游标之后继续。
     */
    @Select("SELECT id, biz_no FROM ledger_journal WHERE biz_code = '' AND id > #{after} ORDER BY id LIMIT #{limit}")
    List<JournalRow> emptyBizCodeAfter(@Param("after") long afterId, @Param("limit") int limit);

    /** 回填：只写 biz_code 仍为空串的凭证（幂等；不动金额、分录与其他列）。 */
    @Update("UPDATE ledger_journal SET biz_code = #{bizCode} WHERE id = #{id} AND biz_code = ''")
    int fillBizCode(@Param("id") long id, @Param("bizCode") String bizCode);

    class JournalRow {
        public Long id;
        public String journalNo;
        public String bizType;
        public String bizNo;
        public String bizCode;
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
