package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bStaff;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** B2B 采购商的请求与响应（id 一律字符串；类名以 B2b 开头）。 */
final class B2bCompanyDtos {

    private B2bCompanyDtos() {}

    /** 计数与最近往来只算查看人看得到的。 */
    record B2bCompanyItem(
            String companyId,
            String name,
            String market,
            String website,
            String scaleNote,
            long contactCount,
            long opportunityCount,
            Instant lastActivityAt,
            int version) {
        static B2bCompanyItem of(CompanyAdminApi.CompanyRow r) {
            return new B2bCompanyItem(
                    String.valueOf(r.companyId()),
                    r.name(),
                    r.market(),
                    r.website(),
                    r.scaleNote(),
                    r.contactCount(),
                    r.opportunityCount(),
                    r.lastActivityAt(),
                    r.version());
        }
    }

    record B2bCompanyDetail(
            String companyId,
            int version,
            String name,
            String market,
            String website,
            String scaleNote,
            boolean anonymized,
            boolean editable,
            Instant createdAt,
            List<B2bCompanyContact> contacts,
            List<B2bCompanyOpportunity> opportunities,
            List<B2bCompanyInquiry> inquiries) {
        static B2bCompanyDetail of(CompanyAdminApi.CompanyDetail d) {
            return new B2bCompanyDetail(
                    String.valueOf(d.companyId()),
                    d.version(),
                    d.name(),
                    d.market(),
                    d.website(),
                    d.scaleNote(),
                    d.anonymized(),
                    d.editable(),
                    d.createdAt(),
                    d.contacts().stream().map(B2bCompanyContact::of).toList(),
                    d.opportunities().stream().map(B2bCompanyOpportunity::of).toList(),
                    d.inquiries().stream().map(B2bCompanyInquiry::of).toList());
        }
    }

    /** 姓名、邮箱、电话都是掩码；明文用 opportunityNo 走商机的 contact/reveal。 */
    record B2bCompanyContact(
            String contactId,
            int version,
            boolean verified,
            boolean anonymized,
            String name,
            String email,
            String phone,
            String market,
            String language,
            Instant lastActivityAt,
            String opportunityNo,
            boolean editable,
            Instant emailRevertableUntil) {
        static B2bCompanyContact of(CompanyAdminApi.ContactItem c) {
            return new B2bCompanyContact(
                    String.valueOf(c.contactId()),
                    c.version(),
                    c.verified(),
                    c.anonymized(),
                    c.name(),
                    c.email(),
                    c.phone(),
                    c.market(),
                    c.language(),
                    c.lastActivityAt(),
                    c.opportunityNo(),
                    c.editable(),
                    c.emailRevertableUntil());
        }
    }

    record B2bCompanyOpportunity(
            String opportunityNo,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            B2bStaff owner,
            String market,
            Instant lastActivityAt,
            Instant createdAt) {
        static B2bCompanyOpportunity of(CompanyAdminApi.OpportunityItem o) {
            return new B2bCompanyOpportunity(
                    o.opportunityNo(),
                    o.status(),
                    o.queue(),
                    o.type(),
                    B2bStaff.of(o.owner()),
                    o.market(),
                    o.lastActivityAt(),
                    o.createdAt());
        }
    }

    record B2bCompanyInquiry(
            String inquiryNo,
            String opportunityNo,
            String contactId,
            InquirySource source,
            InquiryType type,
            boolean signedIn,
            List<String> diffFields,
            boolean adoptable,
            Instant createdAt) {
        static B2bCompanyInquiry of(CompanyAdminApi.InquiryItem i) {
            return new B2bCompanyInquiry(
                    i.inquiryNo(),
                    i.opportunityNo(),
                    String.valueOf(i.contactId()),
                    i.source(),
                    i.type(),
                    i.signedIn(),
                    i.diffFields(),
                    i.adoptable(),
                    i.createdAt());
        }
    }

    /** 整份保存：market、website、scaleNote 空为清掉。 */
    record B2bCompanySaveRequest(
            @NotNull Integer version,
            @NotBlank @Size(max = 160) String name,
            @Size(max = 120) String market,
            @Size(max = 255) String website,
            @Size(max = 300) String scaleNote) {

        @Override
        public String toString() {
            return "B2bCompanySaveRequest[version=" + version + "]";
        }
    }

    /** null = 不改；phone 空串 = 清掉。改姓名或电话须有 b2b:contact 并填理由，只改语言不用。 */
    record B2bContactCorrectRequest(
            @NotNull Integer version,
            @Size(max = 80) String name,
            @Size(max = 40) String phone,
            String language,
            @Size(max = 255) String reason) {

        @Override
        public String toString() {
            return "B2bContactCorrectRequest[version=" + version + "]";
        }
    }

    record B2bContactEmailRequest(
            @NotNull Integer version,
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 255) String reason) {

        @Override
        public String toString() {
            return "B2bContactEmailRequest[version=" + version + "]";
        }
    }

    record B2bContactEmailRevertRequest(
            @NotNull Integer version,
            @NotBlank @Size(max = 255) String reason) {}

    /** @param fields contactName / phone / company；邮箱走更正邮箱 */
    record B2bContactAdoptRequest(
            @NotNull Integer version,
            @NotBlank String inquiryNo,
            @NotEmpty List<String> fields,
            @NotBlank @Size(max = 255) String reason) {}

    /** 写操作都只回号与改了的字段名，页面重新取详情。 */
    record B2bCompanyAck(String companyId, List<String> changed) {}

    record B2bContactAck(String contactId, List<String> changed) {}
}
