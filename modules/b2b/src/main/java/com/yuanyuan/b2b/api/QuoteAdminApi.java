package com.yuanyuan.b2b.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 后台报价（设计 22-B2B 贸易站 §5.3）。每个版本一行、各有报价号；同一商机（含并进来的）最多一份草稿；发送后锁定。金额由这里算：
 * 单价 ≤ 4 位小数，行小计 HALF_UP 到 2 位，总计为小计之和；币种只收 USD（Money 的限制）。平台只存档与发送，不算税费、不收款。
 * 写方法须在调用方的事务里（与审计同事务），且是事务里的第一件事。可见范围与动作判定同 {@link OpportunityAdminApi}。
 */
public interface QuoteAdminApi {

    /** 新版本在前。 */
    List<QuoteView> list(String opportunityNo, B2bViewer viewer);

    QuoteView get(String opportunityNo, String quoteNo, B2bViewer viewer);

    /** 建草稿，返回报价号。已有草稿 B2B_QUOTE_DRAFT_EXISTS；联系人须是这条商机的、没匿名化。 */
    String create(CreateQuoteCommand cmd, B2bViewer viewer);

    /** 改草稿（整体替换，可换收件联系人）。已发送 B2B_QUOTE_LOCKED；版本不符 B2B_CONFLICT。 */
    void update(UpdateQuoteCommand cmd, B2bViewer viewer);

    /** 删草稿。已发送 B2B_QUOTE_LOCKED；版本不符 B2B_CONFLICT。 */
    void deleteDraft(String opportunityNo, String quoteNo, int version, B2bViewer viewer);

    /**
     * 发给买家并锁定：须有明细、贸易术语与未过的有效期（B2B_QUOTE_INCOMPLETE，details.fields）。商机在 QUOTED 之前的置 QUOTED；邮件由事件发。
     */
    void send(String opportunityNo, String quoteNo, int version, B2bViewer viewer);

    /** PDF：草稿带“草稿”字样。按库里的数据当场生成，不读写对象存储。 */
    BuyerQuoteApi.QuotePdf pdf(String opportunityNo, String quoteNo, B2bViewer viewer);

    /**
     * @param quantity 正整数
     * @param unitPrice ≥ 0，最多 4 位小数
     */
    record QuoteLineInput(
            Long listingId, String refNo, String title, long quantity, String unit, BigDecimal unitPrice) {}

    record QuoteContent(
            String currency,
            String tradeTerms,
            LocalDate validUntil,
            String leadTime,
            String paymentTerms,
            String remark,
            List<QuoteLineInput> lines) {

        public QuoteContent {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }

        @Override
        public String toString() {
            return "QuoteContent[lines=" + lines.size() + "]";
        }
    }

    /** @param contactId 发给谁；null = 商机的主联系人 */
    record CreateQuoteCommand(String opportunityNo, Long contactId, QuoteContent content) {}

    /** @param contactId 换成发给谁（须是这条商机的联系人、没匿名化）；null = 不换 */
    record UpdateQuoteCommand(
            String opportunityNo, String quoteNo, int version, Long contactId, QuoteContent content) {}

    /**
     * @param belowFloor 单价低于该商品关联产品的最低 EXW 底价（同币种；b2b-#44）。只是提示，不拦发送，也不给底价数值；没有底价为 false
     */
    record QuoteLineView(
            Long listingId,
            String refNo,
            String title,
            long quantity,
            String unit,
            BigDecimal unitPrice,
            Money lineTotal,
            boolean belowFloor) {}

    /**
     * @param versionNo 报价版本（对外）
     * @param version 乐观锁
     * @param opportunityNo 所属商机（合并进来的是原商机号）
     * @param editable 现在能改、能发（草稿且商机允许）
     */
    record QuoteView(
            String quoteNo,
            int versionNo,
            int version,
            String opportunityNo,
            long contactId,
            boolean sent,
            boolean editable,
            Money total,
            String tradeTerms,
            LocalDate validUntil,
            String leadTime,
            String paymentTerms,
            String remark,
            String language,
            List<QuoteLineView> lines,
            Instant sentAt,
            Instant updatedAt) {

        @Override
        public String toString() {
            return "QuoteView[quoteNo=" + quoteNo + ", versionNo=" + versionNo + "]";
        }
    }
}
