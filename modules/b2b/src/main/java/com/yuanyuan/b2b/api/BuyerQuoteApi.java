package com.yuanyuan.b2b.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 采购商看发给本人的报价（设计 22-B2B 贸易站 §5.3）：只有已发送的，草稿与发给别的联系人的一律当作不存在。 */
public interface BuyerQuoteApi {

    /** 这条询盘所属商机里发给本人的报价，新版本在前；询盘不是本人的返回空。 */
    List<BuyerQuote> listForInquiry(long contactId, String inquiryNo);

    /** 不存在、没发送、不是发给本人的为空。 */
    Optional<QuotePdf> pdf(long contactId, String quoteNo);

    /** @param validUntil 有效期（日期，不带时区），没填为 null */
    record BuyerQuote(String quoteNo, int version, Money total, Instant sentAt, LocalDate validUntil) {}

    record QuotePdf(String fileName, byte[] bytes) {

        @Override
        public String toString() {
            return "QuotePdf[fileName=" + fileName + "]";
        }
    }
}
