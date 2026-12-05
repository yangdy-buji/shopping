package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.AssignRuleApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.QuoteAdminApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bBilingual;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** B2B 商机与报价的请求与响应（id 一律字符串；类名以 B2b 开头）。 */
final class B2bOpportunityDtos {

    private B2bOpportunityDtos() {}

    private static String str(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    record B2bMoney(String amount, String currency) {
        static B2bMoney of(Money m) {
            return new B2bMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record B2bStaff(String id, String name) {
        static B2bStaff of(OpportunityAdminApi.StaffRef r) {
            return r == null ? null : new B2bStaff(String.valueOf(r.staffId()), r.name());
        }
    }

    // ------------------------------------------------------------ 列表与详情

    record B2bOpportunityItem(
            String opportunityNo,
            String company,
            String contactName,
            String market,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            InquirySource source,
            B2bStaff owner,
            String categoryId,
            List<B2bBilingual> itemTitles,
            Instant nextFollowAt,
            boolean followDue,
            boolean firstFollowOverdue,
            String mergedInto,
            Instant lastActivityAt,
            Instant createdAt,
            int version) {
        static B2bOpportunityItem of(OpportunityAdminApi.OpportunityRow r) {
            return new B2bOpportunityItem(
                    r.opportunityNo(),
                    r.company(),
                    r.contactName(),
                    r.market(),
                    r.status(),
                    r.queue(),
                    r.type(),
                    r.source(),
                    B2bStaff.of(r.owner()),
                    str(r.categoryId()),
                    r.itemTitles().stream().map(B2bBilingual::of).toList(),
                    r.nextFollowAt(),
                    r.followDue(),
                    r.firstFollowOverdue(),
                    r.mergedInto(),
                    r.lastActivityAt(),
                    r.createdAt(),
                    r.version());
        }
    }

    record B2bOpportunityDetail(
            String opportunityNo,
            int version,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            InquirySource source,
            String companyId,
            String company,
            String market,
            String categoryId,
            B2bStaff owner,
            Instant nextFollowAt,
            boolean followDue,
            Instant firstFollowedAt,
            String closeReason,
            Instant closedAt,
            String chatSessionId,
            String mergedInto,
            List<String> mergedFrom,
            Instant lastActivityAt,
            Instant createdAt,
            Set<OpportunityAction> actions,
            List<OpportunityStatus> targets,
            List<B2bContactCard> contacts,
            List<B2bInquiryCard> inquiries,
            List<B2bTimelineItem> timeline,
            List<B2bQuote> quotes,
            List<B2bDuplicate> duplicates) {
        static B2bOpportunityDetail of(OpportunityAdminApi.OpportunityDetail d) {
            return new B2bOpportunityDetail(
                    d.opportunityNo(),
                    d.version(),
                    d.status(),
                    d.queue(),
                    d.type(),
                    d.source(),
                    String.valueOf(d.companyId()),
                    d.company(),
                    d.market(),
                    str(d.categoryId()),
                    B2bStaff.of(d.owner()),
                    d.nextFollowAt(),
                    d.followDue(),
                    d.firstFollowedAt(),
                    d.closeReason(),
                    d.closedAt(),
                    str(d.chatSessionId()),
                    d.mergedInto(),
                    d.mergedFrom(),
                    d.lastActivityAt(),
                    d.createdAt(),
                    d.actions(),
                    d.targets(),
                    d.contacts().stream().map(B2bContactCard::of).toList(),
                    d.inquiries().stream().map(B2bInquiryCard::of).toList(),
                    d.timeline().stream().map(B2bTimelineItem::of).toList(),
                    d.quotes().stream().map(B2bQuote::of).toList(),
                    d.duplicates().stream().map(B2bDuplicate::of).toList());
        }
    }

    /** 姓名、邮箱、电话都是掩码；明文走 contact/reveal。 */
    record B2bContactCard(
            String contactId,
            int version,
            boolean primary,
            boolean verified,
            boolean anonymized,
            boolean editable,
            String name,
            String email,
            String phone,
            String company,
            String market,
            String language) {
        static B2bContactCard of(OpportunityAdminApi.ContactCard c) {
            return new B2bContactCard(
                    String.valueOf(c.contactId()),
                    c.version(),
                    c.primary(),
                    c.verified(),
                    c.anonymized(),
                    c.editable(),
                    c.name(),
                    c.email(),
                    c.phone(),
                    c.company(),
                    c.market(),
                    c.language());
        }
    }

    record B2bInquiryItem(String slug, String refNo, B2bBilingual title) {
        static B2bInquiryItem of(InquiryApi.InquiryItem i) {
            return new B2bInquiryItem(i.slug(), i.refNo(), B2bBilingual.of(i.title()));
        }
    }

    record B2bInquiryFile(String attachmentId, String fileName, long size) {
        static B2bInquiryFile of(InquiryApi.InquiryAttachment a) {
            return new B2bInquiryFile(String.valueOf(a.attachmentId()), a.fileName(), a.size());
        }
    }

    record B2bInquiryCard(
            String inquiryNo,
            String contactId,
            InquirySource source,
            InquiryType type,
            Boolean signedIn,
            String market,
            String quantityNote,
            String message,
            String productNote,
            String language,
            String sourcePage,
            Map<String, String> utm,
            String chatSessionId,
            List<String> diffFields,
            boolean adoptable,
            List<B2bInquiryItem> items,
            List<B2bInquiryFile> attachments,
            Instant createdAt) {
        static B2bInquiryCard of(OpportunityAdminApi.InquiryCard c) {
            return new B2bInquiryCard(
                    c.inquiryNo(),
                    String.valueOf(c.contactId()),
                    c.source(),
                    c.type(),
                    c.signedIn(),
                    c.market(),
                    c.quantityNote(),
                    c.message(),
                    c.productNote(),
                    c.language(),
                    c.sourcePage(),
                    c.utm(),
                    str(c.chatSessionId()),
                    c.diffFields(),
                    c.adoptable(),
                    c.items().stream().map(B2bInquiryItem::of).toList(),
                    c.attachments().stream().map(B2bInquiryFile::of).toList(),
                    c.createdAt());
        }
    }

    record B2bTimelineItem(
            String id,
            String type,
            String actorType,
            B2bStaff actor,
            B2bStaff target,
            String refId,
            OpportunityStatus fromStatus,
            OpportunityStatus toStatus,
            Map<String, String> meta,
            String note,
            String originOpportunityNo,
            Instant createdAt) {
        static B2bTimelineItem of(OpportunityAdminApi.TimelineItem t) {
            return new B2bTimelineItem(
                    String.valueOf(t.id()),
                    t.type(),
                    t.actorType(),
                    B2bStaff.of(t.actor()),
                    B2bStaff.of(t.target()),
                    str(t.refId()),
                    t.fromStatus(),
                    t.toStatus(),
                    t.meta(),
                    t.note(),
                    t.originOpportunityNo(),
                    t.createdAt());
        }
    }

    record B2bDuplicate(
            String opportunityNo, String company, OpportunityStatus status, boolean sameContact, Instant createdAt) {
        static B2bDuplicate of(OpportunityAdminApi.Duplicate d) {
            return new B2bDuplicate(d.opportunityNo(), d.company(), d.status(), d.sameContact(), d.createdAt());
        }
    }

    // ------------------------------------------------------------ 动作

    /** 写操作都只回商机号，页面重新取详情（转交后可能已看不到）。 */
    record B2bOpportunityAck(String opportunityNo) {}

    record B2bStatusRequest(
            @NotNull Integer version,
            @NotNull OpportunityStatus status,
            @Size(max = 500) String reason) {}

    record B2bReopenRequest(
            @NotNull Integer version, @Size(max = 500) String reason) {}

    record B2bVersionRequest(@NotNull Integer version) {}

    record B2bTransferRequest(
            @NotNull Integer version,
            @NotBlank String staffId,
            @Size(max = 1000) String note) {}

    record B2bNoteRequest(@NotBlank @Size(max = 4000) String text) {}

    /** @param nextFollowAt 空 = 清除 */
    record B2bFollowUpRequest(@NotNull Integer version, Instant nextFollowAt) {}

    /** @param version 保留的一条的版本；sourceNo 被并的商机号 */
    record B2bMergeRequest(
            @NotNull Integer version, @NotBlank String sourceNo) {}

    record B2bOpportunityCreateRequest(
            @NotBlank String requestId,
            @NotNull InquiryType type,
            @NotBlank @Size(max = 160) String company,
            @NotBlank @Size(max = 80) String contactName,
            @NotBlank @Size(max = 254) String email,
            @Size(max = 40) String phone,
            @NotBlank @Size(max = 120) String market,
            @Size(max = 200) String quantityNote,
            @Size(max = 4000) String message,
            @Size(max = 300) String productNote,
            List<String> listingSlugs,
            @NotBlank String language,
            String ownerId) {

        @Override
        public String toString() {
            return "B2bOpportunityCreateRequest[type=" + type + "]";
        }
    }

    record B2bOpportunityCreated(String opportunityNo, String inquiryNo) {}

    /** 含联系方式明文的导出：筛选同列表，理由必填。 */
    record B2bOpportunityExportRequest(
            Set<OpportunityStatus> statuses,
            OpportunityQueue queue,
            String ownerId,
            Boolean mine,
            Boolean unassigned,
            String categoryId,
            String market,
            InquirySource source,
            InquiryType type,
            Boolean followDue,
            String keyword,
            Boolean includeMerged,
            @NotBlank @Size(max = 255) String reason) {}

    /** @param contactId 空 = 主联系人 */
    record B2bRevealRequest(
            String contactId, @NotBlank @Size(max = 255) String reason) {}

    record B2bContactReveal(
            String contactId,
            String name,
            String email,
            String phone,
            String company,
            Map<String, Map<String, String>> diffs) {
        static B2bContactReveal of(OpportunityAdminApi.ContactReveal r) {
            return new B2bContactReveal(
                    String.valueOf(r.contactId()), r.name(), r.email(), r.phone(), r.company(), r.diffs());
        }

        @Override
        public String toString() {
            return "B2bContactReveal[contactId=" + contactId + "]";
        }
    }

    record B2bAnonymizeRequest(@NotBlank @Size(max = 255) String reason) {}

    /** @param filesPending 还没删掉的附件对象个数，后台每小时重试 */
    record B2bAnonymized(
            String contactId,
            boolean alreadyAnonymized,
            int opportunities,
            int inquiries,
            int attachments,
            int filesPending) {}

    // ------------------------------------------------------------ 报价

    /** @param unitPrice 字符串小数，≥ 0，最多 4 位小数 */
    record B2bQuoteLineInput(
            String listingId,
            @Size(max = 32) String refNo,
            @NotBlank @Size(max = 300) String title,
            @NotNull Long quantity,
            @Size(max = 20) String unit,
            @NotBlank @Size(max = 24) String unitPrice) {}

    /**
     * @param version 改草稿时必填
     * @param contactId 发给谁：建草稿时空 = 主联系人；改草稿时空 = 不换
     */
    record B2bQuoteSaveRequest(
            Integer version,
            String contactId,
            @NotBlank String currency,
            @Size(max = 80) String tradeTerms,
            LocalDate validUntil,
            @Size(max = 200) String leadTime,
            @Size(max = 300) String paymentTerms,
            @Size(max = 1000) String remark,
            @NotNull @Size(max = 100) List<@Valid @NotNull B2bQuoteLineInput> lines) {

        QuoteAdminApi.QuoteContent toApi() {
            return new QuoteAdminApi.QuoteContent(
                    currency,
                    tradeTerms,
                    validUntil,
                    leadTime,
                    paymentTerms,
                    remark,
                    lines.stream()
                            .map(l -> new QuoteAdminApi.QuoteLineInput(
                                    l.listingId() == null || l.listingId().isBlank()
                                            ? null
                                            : B2bAdminSupport.bodyId(l.listingId()),
                                    l.refNo(),
                                    l.title(),
                                    l.quantity(),
                                    l.unit(),
                                    decimal(l.unitPrice())))
                            .toList());
        }

        /** 只收普通小数写法（不收 1e9 之类）。 */
        private static BigDecimal decimal(String s) {
            String v = s.strip();
            if (!v.matches("\\d{1,12}(\\.\\d{1,10})?")) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            return new BigDecimal(v);
        }
    }

    record B2bQuoteLine(
            String listingId,
            String refNo,
            String title,
            long quantity,
            String unit,
            String unitPrice,
            B2bMoney lineTotal,
            /** 单价低于该商品关联产品的最低底价（b2b-#44）：只给提示，不给底价数值。 */
            boolean belowFloor) {}

    record B2bQuote(
            String quoteNo,
            int versionNo,
            int version,
            String opportunityNo,
            String contactId,
            boolean sent,
            boolean editable,
            B2bMoney total,
            String tradeTerms,
            LocalDate validUntil,
            String leadTime,
            String paymentTerms,
            String remark,
            String language,
            List<B2bQuoteLine> lines,
            Instant sentAt,
            Instant updatedAt) {
        static B2bQuote of(QuoteAdminApi.QuoteView v) {
            return new B2bQuote(
                    v.quoteNo(),
                    v.versionNo(),
                    v.version(),
                    v.opportunityNo(),
                    String.valueOf(v.contactId()),
                    v.sent(),
                    v.editable(),
                    B2bMoney.of(v.total()),
                    v.tradeTerms(),
                    v.validUntil(),
                    v.leadTime(),
                    v.paymentTerms(),
                    v.remark(),
                    v.language(),
                    v.lines().stream()
                            .map(l -> new B2bQuoteLine(
                                    str(l.listingId()),
                                    l.refNo(),
                                    l.title(),
                                    l.quantity(),
                                    l.unit(),
                                    l.unitPrice().toPlainString(),
                                    B2bMoney.of(l.lineTotal()),
                                    l.belowFloor()))
                            .toList(),
                    v.sentAt(),
                    v.updatedAt());
        }
    }

    // ------------------------------------------------------------ 分派规则

    record B2bAssignRule(
            String categoryId,
            B2bBilingual categoryName,
            boolean categoryEnabled,
            B2bStaff staff,
            boolean staffActive) {
        static B2bAssignRule of(AssignRuleApi.AssignRule r) {
            return new B2bAssignRule(
                    String.valueOf(r.categoryId()),
                    B2bBilingual.of(r.categoryName()),
                    r.categoryEnabled(),
                    B2bStaff.of(r.staff()),
                    r.staffActive());
        }
    }

    record B2bAssignRuleSaveRequest(@NotBlank String staffId) {}

    record B2bAssignableStaff(String id, String name, boolean lead) {
        static B2bAssignableStaff of(AssignRuleApi.AssignableStaff s) {
            return new B2bAssignableStaff(String.valueOf(s.staffId()), s.name(), s.lead());
        }
    }
}
