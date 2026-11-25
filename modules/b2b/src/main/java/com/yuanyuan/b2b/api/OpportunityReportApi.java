package com.yuanyuan.b2b.api;

import java.time.Instant;
import java.util.List;

/** 商机的统计（调用方 web-admin 的 B2B 报表；设计 22-B2B 贸易站 §8 埋点）。 */
public interface OpportunityReportApi {

    /** 在 [from, to) 内建立的商机，按现在的状态统计；被合并的不算（看保留的一条）。 */
    OpportunityStats stats(Instant from, Instant to);

    /**
     * @param total 进销售漏斗的（SALES 队列）
     * @param other 不进漏斗的（OTHER 队列：供应商或品牌合作、其他）
     * @param stages 漏斗各段，按顺序：NEW、FOLLOWING、QUOTED、SAMPLING、NEGOTIATING、WON
     * @param lost 现在是 LOST 的
     * @param invalid 现在是 INVALID 的
     */
    record OpportunityStats(
            long total,
            long other,
            List<Stage> stages,
            long lost,
            long invalid,
            List<SourceCount> sources,
            FirstResponse firstResponse) {}

    /**
     * @param current 现在停在这个状态的
     * @param reached 到过这一段或更后面的（含后来关闭的；状态可以跳级，跳过的也算到过）。WON 只算现在成交的
     */
    record Stage(OpportunityStatus status, long current, long reached) {}

    record SourceCount(InquirySource source, long total, long won) {}

    /**
     * 首次响应 = 建立到首次跟进（改状态、记备注、定跟进时间、建或发报价）。只算买家来的（不含手工建）、进漏斗的。
     *
     * @param responded 已首次跟进的
     * @param waiting 还没有、且没关闭的
     * @param medianSeconds 中位数；没有为 null
     * @param p90Seconds 第 90 百分位（最近秩）；没有为 null
     */
    record FirstResponse(long responded, long waiting, Long medianSeconds, Long p90Seconds) {}
}
