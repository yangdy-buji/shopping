package com.yuanyuan.b2b.api;

import com.yuanyuan.b2b.api.InquiryApi.InquiryAttachment;
import com.yuanyuan.b2b.api.InquiryApi.InquiryItem;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.QuoteAdminApi.QuoteView;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 后台商机（设计 22-B2B 贸易站 §5.3）。写方法都须在调用方的事务里（与审计同事务），且是事务里的第一件事；{@link #createManual} 例外，自己开事务。
 * 看不到的 B2B_NOT_FOUND；动作不允许 B2B_ACTION_NOT_ALLOWED；版本不符 B2B_CONFLICT。
 */
public interface OpportunityAdminApi {

    PageResult<OpportunityRow> search(OpportunityQuery query, B2bViewer viewer, PageQuery page);

    OpportunityDetail get(String opportunityNo, B2bViewer viewer);

    /** 导出：同列表的筛选与可见范围，最多 limit 行；plainContact 由调用方先核对 b2b:contact 并写审计。 */
    List<ExportRow> export(OpportunityQuery query, B2bViewer viewer, int limit, boolean plainContact);

    /** 按查看人可见范围的待办数（键见 {@code B2bTodoCounts} 的三个商机类型）。 */
    Map<String, Long> todoCounts(B2bViewer viewer);

    /** LOST / INVALID 必填原因（≤ 500）；WON / LOST / INVALID 清掉下次跟进时间。已关闭的走 {@link #reopen}，这里一律 B2B_ACTION_NOT_ALLOWED。 */
    void changeStatus(String opportunityNo, int version, OpportunityStatus to, String reason, B2bViewer viewer);

    /** 主管把已关闭的重开到 FOLLOWING；没关闭的 B2B_ACTION_NOT_ALLOWED。reason 可空。 */
    void reopen(String opportunityNo, int version, String reason, B2bViewer viewer);

    /** 领取未分派的。已有人领走 B2B_ACTION_NOT_ALLOWED 或 B2B_CONFLICT；业务员看不到别人的，返回 B2B_NOT_FOUND。 */
    void claim(String opportunityNo, int version, B2bViewer viewer);

    /** 转交给在职且有商机权限的员工（否则 B2B_STAFF_NOT_ASSIGNABLE）；新负责人收邮件（转给自己不发）。note 可空（≤ 1000，内部）。 */
    void transfer(String opportunityNo, int version, long staffId, String note, B2bViewer viewer);

    /** 备注（1–4000 字，内部可见，密文）。 */
    void addNote(String opportunityNo, String text, B2bViewer viewer);

    /** 下次跟进时间；null = 清除。不能早于现在。 */
    void scheduleFollowUp(String opportunityNo, int version, Instant at, B2bViewer viewer);

    /**
     * 主管把 sourceNo 合并到 keepNo：事件与询盘改指保留的一条（事件记原归属），被并的置 INVALID 并写 merged_into；保留的一条没有负责人的继承被并的，
     * 销售类并进 OTHER 队列的升 SALES，整组有已发送报价的至少推进到 QUOTED；报价留在原商机（号与版本已发出去），
     * 查询按合并后的整组看。被并的有草稿报价时改到保留的一条；两边都有草稿 B2B_QUOTE_DRAFT_EXISTS。
     */
    void merge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer);

    /**
     * 手工建（来源 MANUAL，不发确认信）：业务员建的归自己；主管可指定负责人，不指定按分派规则。requestId 幂等，同一键不同内容
     * COMMON_IDEMPOTENCY_KEY_REUSED。自己开新事务，不要在事务里调用。
     */
    InquiryReceipt createManual(ManualInquiryCommand cmd, B2bViewer viewer);

    /** 联系方式明文。contactId 为空 = 商机的主联系人；不属于这条商机、商机已被合并（去保留的一条看）B2B_NOT_FOUND。调用方同事务写审计。 */
    ContactReveal reveal(String opportunityNo, Long contactId, B2bViewer viewer);

    /** 附件属于这条看得到的商机，否则 B2B_NOT_FOUND。只核对，取内容用 AttachmentApi.read（事务外）。 */
    void requireAttachment(String opportunityNo, long attachmentId, B2bViewer viewer);

    /**
     * @param statuses 空 = 全部
     * @param ownerId 负责人；unassigned 为真时忽略
     * @param followDue 只看下次跟进已到期的（未关闭）
     * @param keyword 商机号、询盘号（精确）或公司名（前缀）
     * @param includeMerged 是否含已被合并的（默认不含）
     */
    record OpportunityQuery(
            Set<OpportunityStatus> statuses,
            OpportunityQueue queue,
            Long ownerId,
            boolean unassigned,
            Long categoryId,
            String market,
            InquirySource source,
            InquiryType type,
            boolean followDue,
            String keyword,
            boolean includeMerged) {

        public OpportunityQuery {
            statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
        }
    }

    record StaffRef(long staffId, String name) {}

    /** @param contactName 掩码 */
    record OpportunityRow(
            String opportunityNo,
            String company,
            String contactName,
            String market,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            InquirySource source,
            StaffRef owner,
            Long categoryId,
            List<Bilingual> itemTitles,
            Instant nextFollowAt,
            boolean followDue,
            boolean firstFollowOverdue,
            String mergedInto,
            Instant lastActivityAt,
            Instant createdAt,
            int version) {}

    /**
     * 详情。联系方式一律掩码，明文走 {@link #reveal}。
     *
     * @param actions 可用动作；targets 可迁到的状态（ADVANCE / LOSE / INVALIDATE 用；已关闭的为空，重开走 reopen）
     * @param mergedInto 已被并到哪条
     * @param duplicates 可能重复的（同联系人或同公司、没被合并过），只给主管
     */
    record OpportunityDetail(
            String opportunityNo,
            int version,
            OpportunityStatus status,
            OpportunityQueue queue,
            InquiryType type,
            InquirySource source,
            long companyId,
            String company,
            String market,
            Long categoryId,
            StaffRef owner,
            Instant nextFollowAt,
            boolean followDue,
            Instant firstFollowedAt,
            String closeReason,
            Instant closedAt,
            Long chatSessionId,
            String mergedInto,
            List<String> mergedFrom,
            Instant lastActivityAt,
            Instant createdAt,
            Set<OpportunityAction> actions,
            List<OpportunityStatus> targets,
            List<ContactCard> contacts,
            List<InquiryCard> inquiries,
            List<TimelineItem> timeline,
            List<QuoteView> quotes,
            List<Duplicate> duplicates) {

        @Override
        public String toString() {
            return "OpportunityDetail[opportunityNo=" + opportunityNo + ", status=" + status + "]";
        }
    }

    /**
     * @param primary 商机的主联系人（报价默认发给他）
     * @param verified 打开过邮件链接（ACTIVE）；false 时页面提示“邮箱未验证”
     * @param editable 查看人能改这位联系人的资料（主管，或有自己负责的未关闭商机、没有别人负责的未关闭或已成交商机）
     */
    record ContactCard(
            long contactId,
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
            String language) {}

    /**
     * @param signedIn 提交时是否已登录；false = 未验证来源。null = 还没有这个信息
     * @param diffFields 表单与联系人资料不同的字段名（contactName / email / phone / company），值走 reveal
     * @param adoptable 查看人能处理这条询盘的差异
     */
    record InquiryCard(
            String inquiryNo,
            long contactId,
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
            Long chatSessionId,
            List<String> diffFields,
            boolean adoptable,
            List<InquiryItem> items,
            List<InquiryAttachment> attachments,
            Instant createdAt) {

        @Override
        public String toString() {
            return "InquiryCard[inquiryNo=" + inquiryNo + "]";
        }
    }

    /**
     * @param type INQUIRY / ASSIGNED / STATUS / NOTE / FOLLOW_UP / QUOTE / MERGED …
     * @param actor 员工；系统与买家为 null
     * @param target ASSIGNED 的新负责人
     * @param originOpportunityNo 合并前所属的商机
     */
    record TimelineItem(
            long id,
            String type,
            String actorType,
            StaffRef actor,
            StaffRef target,
            Long refId,
            OpportunityStatus fromStatus,
            OpportunityStatus toStatus,
            Map<String, String> meta,
            String note,
            String originOpportunityNo,
            Instant createdAt) {

        @Override
        public String toString() {
            return "TimelineItem[id=" + id + ", type=" + type + "]";
        }
    }

    record Duplicate(
            String opportunityNo, String company, OpportunityStatus status, boolean sameContact, Instant createdAt) {}

    record ManualInquiryCommand(
            String requestId,
            InquiryType type,
            String company,
            String contactName,
            String email,
            String phone,
            String market,
            String quantityNote,
            String message,
            String productNote,
            List<String> listingSlugs,
            String language,
            Long ownerId) {

        @Override
        public String toString() {
            return "ManualInquiryCommand[type=" + type + "]";
        }
    }

    /** @param diffs 每条询盘里与资料不同的内容：询盘号 → 字段 → 值 */
    record ContactReveal(
            long contactId,
            String name,
            String email,
            String phone,
            String company,
            Map<String, Map<String, String>> diffs) {

        @Override
        public String toString() {
            return "ContactReveal[contactId=" + contactId + "]";
        }
    }

    /** @param closeReason 员工写的自由文本，可能带联系方式，只随明文导出 */
    record ExportRow(
            OpportunityRow row, String contactName, String email, String phone, String closeReason, int inquiryCount) {

        @Override
        public String toString() {
            return "ExportRow[" + row.opportunityNo() + "]";
        }
    }
}
