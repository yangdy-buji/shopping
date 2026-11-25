package com.yuanyuan.b2b.api;

import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 询盘：提交（同时生成商机）与采购商看自己的询盘（设计 22-B2B 贸易站 §5.2、§5.3）。 */
public interface InquiryApi {

    /**
     * 公司、联系人、询盘、附件引用、商机在同一事务；确认信与内部邮件提交后由事件发。自己开新事务并在唯一键冲突时整体重来，不要在事务里调用。
     * 防刷（{@link B2bGuardApi}）由调用方先做。
     */
    InquiryReceipt submit(SubmitInquiryCommand cmd);

    /**
     * 同一请求号已经提交过：同样内容返回首次的号，内容不同 COMMON_IDEMPOTENCY_KEY_REUSED，没提交过为空。只读，校验与 {@link #submit}
     * 相同；调用方在人机验证之前先查，重试不必再过一次验证。
     */
    Optional<InquiryReceipt> findReplay(SubmitInquiryCommand cmd);

    /** 形状与真的一样的询盘号，不落库（honeypot 命中时返回给机器人）。 */
    String decoyInquiryNo();

    /** 本人的询盘，新的在前。 */
    PageResult<MyInquiryRow> myInquiries(long contactId, PageQuery page);

    /** 不是本人的 B2B_NOT_FOUND。 */
    MyInquiry myInquiry(long contactId, String inquiryNo);

    record InquiryReceipt(String inquiryNo, String opportunityNo) {}

    /** @param itemTitles 提交时的标题快照（双语，接口层按语言取） */
    record MyInquiryRow(
            String inquiryNo,
            InquiryType type,
            BuyerStatus status,
            Instant createdAt,
            List<Bilingual> itemTitles,
            boolean hasQuote) {}

    /** @param submittedSignedIn 本人登录后提交；false = 没登录、用这个邮箱提交的，可能不是本人 */
    record MyInquiry(
            String inquiryNo,
            InquiryType type,
            BuyerStatus status,
            Instant createdAt,
            String market,
            String productNote,
            String quantityNote,
            String message,
            List<InquiryItem> items,
            List<InquiryAttachment> attachments,
            List<MyQuote> quotes,
            Long chatSessionId,
            boolean submittedSignedIn) {

        @Override
        public String toString() {
            return "MyInquiry[inquiryNo=" + inquiryNo + ", status=" + status + "]";
        }
    }

    record InquiryItem(String slug, String refNo, Bilingual title) {}

    record InquiryAttachment(long attachmentId, String fileName, long size) {

        @Override
        public String toString() {
            return "InquiryAttachment[attachmentId=" + attachmentId + "]";
        }
    }

    /** 发给本人的报价（只有 SENT），新版本在前。 */
    record MyQuote(String quoteNo, int version, Money total, Instant sentAt, LocalDate validUntil) {}
}
