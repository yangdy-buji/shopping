package com.yuanyuan.b2b.api;

import com.yuanyuan.b2b.api.OpportunityAdminApi.StaffRef;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 后台采购商（设计 22-B2B 贸易站 §4.2、§5.1，b2b-#37）。可见范围与商机同口径：业务员只看自己负责的与未分派的商机涉及的公司、联系人，主管看全部；
 * 看不到的 B2B_NOT_FOUND。改资料须是主管，或涉及的商机有自己负责的、且没有别人负责的未关闭商机（只有未分派的先去领取），否则
 * B2B_ACTION_NOT_ALLOWED。
 *
 * <p>写方法都须在调用方的事务里（与审计同事务），且是事务里的第一件事；返回实际改了的字段名（没有变化为空，不升版本）。
 * 版本不符、并发 B2B_CONFLICT；已匿名化 B2B_CONTACT_ANONYMIZED。
 */
public interface CompanyAdminApi {

    /** 最近往来的在前；不含已匿名化的公司。 */
    PageResult<CompanyRow> search(CompanyQuery query, B2bViewer viewer, PageQuery page);

    CompanyDetail get(long companyId, B2bViewer viewer);

    /**
     * 改名后去重键按新名称与原来的邮箱域名重算；与另一家公司相同，主管 B2B_COMPANY_EXISTS（不自动合并），
     * 其余 B2B_CONFLICT（不透露看不到的公司）。
     */
    Set<String> updateCompany(long companyId, CompanyEdit edit, B2bViewer viewer);

    Set<String> correctContact(long contactId, ContactEdit edit, B2bViewer viewer);

    /**
     * 更正邮箱（主管；另须 b2b:contact，由调用方核对）：状态回 UNVERIFIED，旧邮箱登录的会话与发过的链接立即失效，提交后给新邮箱发验证链接、
     * 给验证过的旧邮箱发通知；旧邮箱留 30 天。
     * 新邮箱是别的联系人的 B2B_EMAIL_TAKEN；与现在的相同 COMMON_INVALID_ARGUMENT（email）。
     */
    void correctEmail(long contactId, int version, String email, B2bViewer viewer);

    /**
     * 撤销最近一次更正（主管；另须 b2b:contact，由调用方核对）：7 天内、现在还是那次更正成的邮箱；恢复旧邮箱与更正前的状态，新邮箱登录的会话与
     * 发过的链接立即失效。没有可撤销的 B2B_ACTION_NOT_ALLOWED；旧邮箱已是别的联系人的 B2B_EMAIL_TAKEN。
     */
    void revertEmail(long contactId, int version, B2bViewer viewer);

    /**
     * 把这条询盘里填的内容采纳到联系人资料。公司名的口径同本人改资料：公司只有本人一个联系人就改名，否则改挂另一家。
     * 询盘里没有这项差异 COMMON_INVALID_ARGUMENT（fields）。采纳后这一项不再算差异。
     */
    Set<String> adoptDiff(
            long contactId, int version, String inquiryNo, Set<ContactDiffField> fields, B2bViewer viewer);

    /**
     * @param keyword 公司名（包含）
     * @param market 国家 / 市场（开头匹配）
     * @param openOnly 只看有未关闭商机的
     * @param mine 只看有自己负责的商机的
     */
    record CompanyQuery(String keyword, String market, boolean openOnly, boolean mine) {}

    /** 两个计数与最近往来都只算查看人看得到的。 */
    record CompanyRow(
            long companyId,
            String name,
            String market,
            String website,
            String scaleNote,
            long contactCount,
            long opportunityCount,
            Instant lastActivityAt,
            int version) {

        @Override
        public String toString() {
            return "CompanyRow[" + companyId + "]";
        }
    }

    /**
     * @param editable 查看人能改公司资料
     * @param opportunities 看得到的，未被合并的，最近往来的在前，最多 200 条
     * @param inquiries 这些商机里本公司或本公司联系人的询盘，新的在前，最多 200 条
     */
    record CompanyDetail(
            long companyId,
            int version,
            String name,
            String market,
            String website,
            String scaleNote,
            boolean anonymized,
            boolean editable,
            Instant createdAt,
            List<ContactItem> contacts,
            List<OpportunityItem> opportunities,
            List<InquiryItem> inquiries) {

        @Override
        public String toString() {
            return "CompanyDetail[" + companyId + "]";
        }
    }

    /**
     * 姓名、邮箱、电话都是掩码；明文走 {@link OpportunityAdminApi#reveal}（用 opportunityNo）。
     *
     * @param opportunityNo 最近一条看得到的商机；没有为 null
     * @param editable 查看人能改这位联系人
     * @param emailRevertableUntil 主管可在此之前撤销最近一次邮箱更正；不能为 null
     */
    record ContactItem(
            long contactId,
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

        @Override
        public String toString() {
            return "ContactItem[" + contactId + "]";
        }
    }

    record OpportunityItem(
            String opportunityNo,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            StaffRef owner,
            String market,
            Instant lastActivityAt,
            Instant createdAt) {}

    /**
     * @param diffFields 与联系人资料不同的字段名（contactName / email / phone / company）
     * @param adoptable 查看人能处理这条询盘的差异（询盘所在商机由他负责且能改这位联系人，或主管）
     */
    record InquiryItem(
            String inquiryNo,
            String opportunityNo,
            long contactId,
            InquirySource source,
            InquiryType type,
            boolean signedIn,
            List<String> diffFields,
            boolean adoptable,
            Instant createdAt) {}

    /** 整份保存：market、website、scaleNote 空为清掉。 */
    record CompanyEdit(int version, String name, String market, String website, String scaleNote) {

        @Override
        public String toString() {
            return "CompanyEdit[version=" + version + "]";
        }
    }

    /** null = 不改；phone 空串 = 清掉；name、language 不能清。 */
    record ContactEdit(int version, String name, String phone, String language) {

        @Override
        public String toString() {
            return "ContactEdit[version=" + version + "]";
        }
    }
}
