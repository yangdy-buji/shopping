package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.instant;
import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CounterNoticeInput;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.GuestContactApi.ContactView;
import com.yuanyuan.cs.api.NoticeStage;
import com.yuanyuan.cs.api.NoticeView;
import com.yuanyuan.cs.api.OpsCaseApi.CounterContactView;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.ReportNoticeApi;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.domain.NoticeRules;
import com.yuanyuan.cs.domain.ResolutionCode;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.NoticeMapper;
import com.yuanyuan.cs.infrastructure.NoticeRow;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 举报与侵权通知（设计 §3.3；迭代 5 切片 5D）：公开受理（要素校验、联系方式加密、侵权通知自动法律保留、受理回执）→ 完整性 / 属实判定 →
 * 下架（商品 banOffers，只记录本通知实际封禁的 offer）→ 版权反通知（要素校验、联系方式加密、等待期 10–14 个工作日）→ 恢复或维持。
 * 动作的可执行判定只在 {@link NoticeRules}（详情 actions 与写操作共用）。给站外请求方的邮件经 sendNow（只含工单号、阶段与日期），
 * 失败只记工单号。所有写操作在调用方事务内执行。
 */
@Service
class NoticeService implements ReportNoticeApi {

    static final String CONFIG_WAIT_DAYS = "cs.counter-notice.wait-business-days";
    static final int MAX_OFFERS = 20;
    static final int MAX_URLS = 20;

    private static final Logger log = LoggerFactory.getLogger(NoticeService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US).withZone(NoticeRules.BUSINESS_ZONE);

    private final CaseService cases;
    private final NoticeMapper notices;
    private final GuestContacts contacts;
    private final CatalogAdminApi catalog;
    private final NotificationSendApi notifications;
    private final SecretCipher cipher;
    private final SysConfig config;
    private final JdbcClient jdbc;
    private final String buyerBaseUrl;

    NoticeService(
            CaseService cases,
            NoticeMapper notices,
            GuestContacts contacts,
            CatalogAdminApi catalog,
            NotificationSendApi notifications,
            @Lazy SecretCipher cipher,
            SysConfig config,
            JdbcClient jdbc,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.cases = cases;
        this.notices = notices;
        this.contacts = contacts;
        this.catalog = catalog;
        this.notifications = notifications;
        this.cipher = cipher;
        this.config = config;
        this.jdbc = jdbc;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    // ---------------------------------------------------------------- 受理

    /**
     * 提交举报或侵权通知（按提交人与 requestId 幂等，重放返回原工单）：校验类型、商品数上限与各字段长度，按类型检查法定要素（缺的报
     * cs.noticeElementMissing 并列出全部缺项）。侵权通知建 IP_NOTICE 工单（P2，提交人为权利人），其余建 REPORT 工单（违禁品 P2，其余 P3）。
     *
     * 新建时记通知详情与联系人（邮箱等只存联系人表），侵权通知加法务保全；非登录买家提交且留了邮箱的发受理回执。
     */
    @Override
    @Transactional
    public ReportResult submit(SubmitReportCommand cmd) {
        String requestId = CsSupport.require(cmd.requestId(), "requestId", 64);
        Form f = parseForm(cmd);
        requireElements(f, cmd);
        String email = f.email();
        boolean ip = f.ip();
        boolean buyer = f.buyer();
        String emailHash = email == null ? null : Hashes.emailHash(email);
        RequesterType requester = ip ? RequesterType.RIGHTS_HOLDER : buyer ? RequesterType.BUYER : RequesterType.GUEST;
        long requesterId = requester == RequesterType.BUYER ? cmd.buyerId() : 0;
        String subjectKey = buyer ? "B" + cmd.buyerId() : emailHash;
        CaseService.Opened o = openCase(f, requestId, requester, requesterId, subjectKey);
        if (o.created()) {
            recordNotice(o, f, cmd, emailHash, requester);
        }
        return new ReportResult(o.row().caseNo, o.row().type, o.created());
    }

    /** 已规整的提交内容。 */
    private record Form(
            String kind,
            boolean ip,
            List<Long> offerIds,
            List<String> urls,
            String description,
            String work,
            String name,
            String email,
            String phone,
            String address,
            String signature,
            boolean buyer) {}

    /** 校验类型、商品数上限与各字段长度，规整提交内容。 */
    private Form parseForm(SubmitReportCommand cmd) {
        String kind = CsSupport.require(cmd.kind(), "kind", 16).toUpperCase(Locale.ROOT);
        if (!NoticeRules.KINDS.contains(kind)) {
            throw CsSupport.invalid(
                    "kind", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownReportKind"));
        }
        boolean ip = NoticeRules.isIpNotice(kind);
        List<Long> offerIds = cmd.offerIds() == null
                ? List.of()
                : cmd.offerIds().stream().filter(Objects::nonNull).distinct().toList();
        List<String> urls = urls(cmd.infringingUrls());
        if (offerIds.size() > MAX_OFFERS) {
            throw CsSupport.invalid(
                    "offerIds", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.tooManyOffers"));
        }
        String description = CsSupport.optional(cmd.description(), "description", 2000);
        String work = CsSupport.optional(cmd.workDescription(), "workDescription", 2000);
        String name = CsSupport.optional(cmd.name(), "name", 100);
        String email =
                cmd.email() == null || cmd.email().isBlank() ? null : GuestContactService.normalizeEmail(cmd.email());
        String phone = CsSupport.optional(cmd.phone(), "phone", 40);
        String address = CsSupport.optional(cmd.address(), "address", 300);
        String signature = CsSupport.optional(cmd.signature(), "signature", 128);
        boolean buyer = cmd.buyerId() > 0;
        return new Form(kind, ip, offerIds, urls, description, work, name, email, phone, address, signature, buyer);
    }

    /** 按类型检查法定要素，缺的报 cs.noticeElementMissing 并列出全部缺项。 */
    private static void requireElements(Form f, SubmitReportCommand cmd) {
        String kind = f.kind();
        List<Long> offerIds = f.offerIds();
        List<String> urls = f.urls();
        String description = f.description();
        String work = f.work();
        String name = f.name();
        String email = f.email();
        String phone = f.phone();
        String address = f.address();
        String signature = f.signature();
        boolean buyer = f.buyer();
        List<String> missing = NoticeRules.missing(
                new NoticeRules.Submission(
                        kind,
                        offerIds.size(),
                        urls.size(),
                        description,
                        work,
                        name,
                        email,
                        phone,
                        address,
                        cmd.goodFaithStatement(),
                        cmd.accuracyStatement(),
                        signature),
                buyer);
        if (!missing.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "cs.noticeElementMissing", missing.getFirst()),
                    Map.of("field", missing.getFirst(), "missing", missing));
        }
    }

    /** 建 IP_NOTICE 或 REPORT 工单（按提交人与 requestId 幂等）。 */
    private CaseService.Opened openCase(
            Form f, String requestId, RequesterType requester, long requesterId, String subjectKey) {
        String kind = f.kind();
        boolean ip = f.ip();
        List<Long> offerIds = f.offerIds();
        List<String> urls = f.urls();
        String description = f.description();
        String work = f.work();
        return cases.open(new CaseService.OpenSpec(
                "RPT:" + Hashes.sha256Hex(subjectKey + ":" + requestId).substring(0, 56),
                ip ? CaseType.IP_NOTICE : CaseType.REPORT,
                kind,
                CaseChannel.WEB,
                "REPORT_FORM",
                "",
                requester,
                requesterId,
                null,
                null,
                null,
                0,
                ip || "PROHIBITED_ITEM".equals(kind) ? Priority.P2 : Priority.P3,
                ip ? "IP_NOTICE" : "REPORT",
                subject(kind, offerIds.size(), urls.size()),
                ip ? work : description,
                CaseVisibility.ALL,
                offerIds.isEmpty() ? 0L : offerIds.getFirst()));
    }

    /** 新建工单时记通知详情与联系人，侵权通知加法务保全，非登录买家留了邮箱的发受理回执。 */
    private void recordNotice(
            CaseService.Opened o, Form f, SubmitReportCommand cmd, String emailHash, RequesterType requester) {
        String kind = f.kind();
        boolean ip = f.ip();
        List<Long> offerIds = f.offerIds();
        List<String> urls = f.urls();
        String description = f.description();
        String work = f.work();
        String name = f.name();
        String email = f.email();
        String phone = f.phone();
        String address = f.address();
        String signature = f.signature();
        Instant now = cases.now();
        NoticeRow n = new NoticeRow();
        n.caseNo = o.row().caseNo;
        n.kind = kind;
        n.offerIds = JSON.writeValueAsString(offerIds);
        n.description = description;
        n.workDescription = work;
        n.infringingUrls = urls.isEmpty() ? null : JSON.writeValueAsString(urls);
        n.goodFaithStatement = cmd.goodFaithStatement() ? 1 : 0;
        n.accuracyStatement = cmd.accuracyStatement() ? 1 : 0;
        n.signature = signature;
        n.completeness = "COMPLETE"; // 要素已在上面校验；实质性判定由 reviewNotice 完成
        n.stage = NoticeStage.RECEIVED.name();
        n.createdAt = ldt(now);
        n.updatedAt = n.createdAt;
        notices.insertIgnore(n);
        if (email != null) {
            contacts.save(n.caseNo, emailHash, email, name, ip ? phone : null, ip ? address : null);
        }
        if (ip) {
            cases.legalHold(o.row(), true, "IP_NOTICE", "SYSTEM", 0, now);
        }
        if (requester != RequesterType.BUYER && email != null) {
            send(n.caseNo, "CS_NOTICE_RECEIVED", email, Map.of("reviewWithin", ip ? "2 business days" : "2 days"));
        }
    }

    /** 涉及商品数：链接通常指向同一批商品，取两者较大者，不相加（1 个商品 + 它的链接算 1 个，变更 iteration-5 #770）。 */
    static String subject(String kind, int offers, int urls) {
        return subject(kind, Math.max(offers, urls));
    }

    private static String subject(String kind, int items) {
        String what = switch (kind) {
            case "COPYRIGHT" -> "Copyright notice";
            case "TRADEMARK" -> "Trademark notice";
            case "PROHIBITED_ITEM" -> "Report: prohibited item";
            case "COUNTERFEIT" -> "Report: counterfeit item";
            default -> "Report: other concern";
        };
        return what + " (" + items + (items == 1 ? " listing)" : " listings)");
    }

    /** 侵权材料链接：http(s)、每条 ≤ 500、最多 20 条，去重。 */
    static List<String> urls(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(new LinkedHashSet<>(raw.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList()));
        if (out.size() > MAX_URLS) {
            throw CsSupport.invalid(
                    "infringingUrls", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.tooManyUrls"));
        }
        for (String u : out) {
            String l = u.toLowerCase(Locale.ROOT);
            if (u.length() > 500 || !(l.startsWith("https://") || l.startsWith("http://"))) {
                throw CsSupport.invalid(
                        "infringingUrls", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.urlInvalid"));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 坐席 / 法务

    void review(String caseNo, boolean complete, String reason, long operatorId) {
        CaseRow c = cases.require(caseNo);
        NoticeRow n = require(c);
        Instant now = cases.now();
        NoticeRules.require("REVIEW_NOTICE", CaseStatus.valueOf(c.status), facts(n), now);
        String why = complete ? CsSupport.optional(reason, "reason", 500) : CsSupport.require(reason, "reason", 500);
        n.reviewedAt = ldt(now);
        n.reviewedBy = operatorId;
        n.reviewReason = why;
        if (complete) {
            n.completeness = "COMPLETE";
            save(n, now);
            cases.timeline(
                    caseNo,
                    null,
                    "NOTE",
                    null,
                    null,
                    "AGENT",
                    operatorId,
                    "Notice reviewed: complete" + (why == null ? "" : " - " + why),
                    null,
                    CaseVisibility.INTERNAL,
                    now);
            return;
        }
        n.completeness = "INCOMPLETE";
        NoticeRules.requireMove(NoticeStage.valueOf(n.stage), NoticeStage.REJECTED);
        n.stage = NoticeStage.REJECTED.name();
        n.decisionReason = why;
        n.decidedBy = operatorId;
        n.decidedAt = n.reviewedAt;
        save(n, now);
        cases.resolveVia(c, ResolutionCode.REJECTED, why, "AGENT", operatorId, now);
        boolean ip = NoticeRules.isIpNotice(n.kind);
        notifyRequester(
                c,
                ip ? "CS_NOTICE_INCOMPLETE" : "CS_NOTICE_CLOSED",
                ip
                        ? Map.of("reason", why, "policyUrl", buyerBaseUrl + "/policies/intellectual-property")
                        : Map.of("outcome", why));
    }

    void takedown(String caseNo, List<Long> offerIds, long operatorId) {
        CaseRow c = cases.require(caseNo);
        NoticeRow n = require(c);
        Instant now = cases.now();
        NoticeRules.require("TAKEDOWN", CaseStatus.valueOf(c.status), facts(n), now);
        List<Long> ids = offerIds == null || offerIds.isEmpty()
                ? longs(n.offerIds)
                : offerIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            throw CsSupport.invalid(
                    "offerIds",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldRequired", "offerIds"));
        }
        if (ids.size() > MAX_OFFERS) {
            throw CsSupport.invalid(
                    "offerIds", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.tooManyOffers"));
        }
        BatchResult r = catalog.banOffers(
                ids, (CaseType.IP_NOTICE.name().equals(c.type) ? "IP_NOTICE:" : "REPORT:") + caseNo, operatorId);
        if (r.succeeded().isEmpty()) {
            throw new BizException(CsError.CS_TAKEDOWN_FAILED);
        }
        NoticeRules.requireMove(NoticeStage.RECEIVED, NoticeStage.TAKEN_DOWN);
        NoticeRules.requireMove(NoticeStage.TAKEN_DOWN, NoticeStage.SELLER_NOTIFIED);
        n.stage = NoticeStage.SELLER_NOTIFIED.name();
        n.takenDownAt = ldt(now);
        n.takenDownOfferIds = JSON.writeValueAsString(r.succeeded());
        save(n, now);
        cases.timeline(
                caseNo,
                null,
                "TAKEDOWN",
                null,
                null,
                "AGENT",
                operatorId,
                "Taken down offers " + r.succeeded()
                        + (r.failed().isEmpty()
                                ? ""
                                : "; not taken down (already banned or missing) "
                                        + r.failed().keySet())
                        + ". Seller notified (self-operated: product operations).",
                null,
                CaseVisibility.INTERNAL,
                now);
        cases.timeline(
                caseNo,
                null,
                "TAKEDOWN",
                null,
                null,
                "AGENT",
                operatorId,
                "The reported listing(s) have been removed.",
                null,
                CaseVisibility.ALL,
                now);
        notifyRequester(c, "CS_NOTICE_TAKEN_DOWN", Map.of("takenDownOn", DATE.format(now)));
    }

    /**
     * 登记反通知（坐席代录，须在允许反通知的阶段）：校验法定要素（缺的报 cs.noticeElementMissing 并列出全部缺项），通知进入等待期，
     * 恢复日 = 现在加若干工作日（运行参数 cs.counter-notice.wait-business-days，限定在允许范围内）。反通知内容存通知行，联系方式加密另存；时间线写一条
     * 双方可见的说明并通知原通知人。
     */
    void counterNotice(String caseNo, CounterNoticeInput in, long operatorId) {
        CaseRow c = cases.require(caseNo);
        NoticeRow n = require(c);
        Instant now = cases.now();
        NoticeRules.require("COUNTER_NOTICE", CaseStatus.valueOf(c.status), facts(n), now);
        if (in == null) {
            throw CsSupport.invalid(
                    "statement",
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.noticeElementMissing", "statement"));
        }
        List<String> missing = NoticeRules.missingCounter(
                in.statement(),
                in.materialLocation(),
                in.contactName(),
                in.contactEmail(),
                in.contactPhone(),
                in.contactAddress(),
                in.consentToJurisdiction(),
                in.signature());
        if (!missing.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "cs.noticeElementMissing", missing.getFirst()),
                    Map.of("field", missing.getFirst(), "missing", missing));
        }
        Map<String, Object> counter = new LinkedHashMap<>();
        counter.put("statement", CsSupport.require(in.statement(), "statement", 2000));
        counter.put("materialLocation", CsSupport.require(in.materialLocation(), "materialLocation", 1000));
        counter.put("consentToJurisdiction", true);
        counter.put("signature", CsSupport.require(in.signature(), "signature", 128));
        Map<String, String> contact = new LinkedHashMap<>();
        contact.put("name", CsSupport.require(in.contactName(), "contactName", 100));
        contact.put("email", GuestContactService.normalizeEmail(in.contactEmail()));
        contact.put("phone", CsSupport.require(in.contactPhone(), "contactPhone", 40));
        contact.put("address", CsSupport.require(in.contactAddress(), "contactAddress", 300));
        NoticeRules.requireMove(NoticeStage.valueOf(n.stage), NoticeStage.COUNTER_RECEIVED);
        NoticeRules.requireMove(NoticeStage.COUNTER_RECEIVED, NoticeStage.WAITING_PERIOD);
        int days = NoticeRules.clampWaitDays(config.getInt(CONFIG_WAIT_DAYS, NoticeRules.DEFAULT_WAIT_BUSINESS_DAYS));
        Instant due = NoticeRules.plusBusinessDays(now, days);
        n.stage = NoticeStage.WAITING_PERIOD.name();
        n.counterNotice = JSON.writeValueAsString(counter);
        n.counterReceivedAt = ldt(now);
        n.restoreDueAt = ldt(due);
        save(n, now);
        jdbc.sql("UPDATE report_notice SET counter_contact_cipher = :c WHERE case_no = :no")
                .param("c", cipher.encrypt(JSON.writeValueAsString(contact).getBytes(StandardCharsets.UTF_8)))
                .param("no", caseNo)
                .update();
        cases.timeline(
                caseNo,
                null,
                "NOTE",
                null,
                null,
                "AGENT",
                operatorId,
                "Counter-notice received and forwarded to the notice sender. The material may be restored after "
                        + DATE.format(due) + " unless the notice sender reports a court action.",
                null,
                CaseVisibility.ALL,
                now);
        notifyRequester(c, "CS_COUNTER_NOTICE_RECEIVED", Map.of("restoreDueOn", DATE.format(due)));
    }

    void rightsHolderAction(String caseNo, String note, long operatorId) {
        CaseRow c = cases.require(caseNo);
        NoticeRow n = require(c);
        Instant now = cases.now();
        NoticeRules.require("RIGHTS_HOLDER_ACTION", CaseStatus.valueOf(c.status), facts(n), now);
        n.rightsHolderAction = 1;
        save(n, now);
        String text = CsSupport.optional(note, "note", 500);
        cases.timeline(
                caseNo,
                null,
                "NOTE",
                null,
                null,
                "AGENT",
                operatorId,
                "Rights holder reported a court action; the material stays down" + (text == null ? "" : ": " + text),
                null,
                CaseVisibility.INTERNAL,
                now);
    }

    void restoreOrUphold(String caseNo, boolean restore, String reason, long operatorId) {
        CaseRow c = cases.require(caseNo);
        NoticeRow n = require(c);
        Instant now = cases.now();
        NoticeRules.require(restore ? "RESTORE" : "UPHOLD", CaseStatus.valueOf(c.status), facts(n), now);
        String why = CsSupport.require(reason, "reason", 500);
        NoticeStage to = restore ? NoticeStage.RESTORED : NoticeStage.UPHELD;
        NoticeRules.requireMove(NoticeStage.valueOf(n.stage), to);
        String note;
        if (restore) {
            List<Long> ids = longs(n.takenDownOfferIds);
            BatchResult r = ids.isEmpty() ? new BatchResult(List.of(), Map.of()) : catalog.unbanOffers(ids, operatorId);
            note = "Restored offers " + r.succeeded() + " (off shelf until operations relist them)"
                    + (r.failed().isEmpty() ? "" : "; could not restore " + r.failed());
        } else {
            note = "Takedown upheld";
        }
        n.stage = to.name();
        n.decisionReason = why;
        n.decidedBy = operatorId;
        n.decidedAt = ldt(now);
        save(n, now);
        cases.timeline(
                caseNo,
                null,
                "NOTE",
                null,
                null,
                "AGENT",
                operatorId,
                note + ": " + why,
                null,
                CaseVisibility.INTERNAL,
                now);
        cases.resolveVia(
                c, restore ? ResolutionCode.RESTORED : ResolutionCode.TAKEN_DOWN, why, "AGENT", operatorId, now);
        notifyRequester(
                c,
                "CS_NOTICE_CLOSED",
                Map.of(
                        "outcome",
                        restore ? "The material was restored after review." : "The material remains removed."));
    }

    /** 等待期届满提醒（不自动恢复）：时间线提醒法务并记 restore_reminded_at，只提醒一次。 */
    boolean remindRestoreDue(String caseNo) {
        NoticeRow n = notices.findByNo(caseNo);
        if (n == null || !NoticeStage.WAITING_PERIOD.name().equals(n.stage) || n.restoreRemindedAt != null) {
            return false;
        }
        Instant now = cases.now();
        n.restoreRemindedAt = ldt(now);
        save(n, now);
        cases.timeline(
                caseNo,
                null,
                "SLA_BREACHED",
                null,
                null,
                "SYSTEM",
                0,
                "Counter-notice waiting period ended. Legal: restore or uphold"
                        + (n.rightsHolderAction != null && n.rightsHolderAction == 1
                                ? " (court action reported: uphold)"
                                : ""),
                null,
                CaseVisibility.INTERNAL,
                now);
        return true;
    }

    CounterContactView counterContact(String caseNo) {
        byte[] c = jdbc.sql("SELECT counter_contact_cipher FROM report_notice WHERE case_no = :no")
                .param("no", caseNo)
                .query((rs, i) -> rs.getBytes(1))
                .optional()
                .orElse(null);
        if (c == null) {
            return null;
        }
        Map<String, String> m = JSON.readValue(
                new String(cipher.decrypt(c), StandardCharsets.UTF_8), new TypeReference<Map<String, String>>() {});
        return new CounterContactView(caseNo, m.get("name"), m.get("email"), m.get("phone"), m.get("address"));
    }

    void releaseLegalHold(String caseNo, String reason, long operatorId) {
        CaseRow c = cases.require(caseNo);
        String why = CsSupport.require(reason, "reason", 64);
        if (c.legalHold == null || c.legalHold == 0) {
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "RELEASE_LEGAL_HOLD", c.status));
        }
        cases.legalHold(c, false, why, "AGENT", operatorId, cases.now());
    }

    // ---------------------------------------------------------------- 查询与判定

    NoticeRow find(String caseNo) {
        return notices.findByNo(caseNo);
    }

    /** 通知事实（null 表示不是举报 / 侵权通知工单）。 */
    static NoticeRules.Facts facts(NoticeRow n) {
        return n == null
                ? null
                : new NoticeRules.Facts(
                        n.kind,
                        NoticeStage.valueOf(n.stage),
                        "COMPLETE".equals(n.completeness),
                        n.reviewedAt != null,
                        instant(n.restoreDueAt),
                        n.rightsHolderAction != null && n.rightsHolderAction == 1);
    }

    static NoticeView view(NoticeRow n) {
        if (n == null) {
            return null;
        }
        NoticeView.CounterNoticeView counter = null;
        if (n.counterNotice != null) {
            Map<String, Object> m = JSON.readValue(n.counterNotice, new TypeReference<Map<String, Object>>() {});
            counter = new NoticeView.CounterNoticeView(
                    str(m.get("statement")),
                    str(m.get("materialLocation")),
                    Boolean.TRUE.equals(m.get("consentToJurisdiction")),
                    str(m.get("signature")),
                    instant(n.counterReceivedAt));
        }
        return new NoticeView(
                n.kind,
                longs(n.offerIds),
                n.description,
                n.workDescription,
                n.infringingUrls == null
                        ? List.of()
                        : JSON.readValue(n.infringingUrls, new TypeReference<List<String>>() {}),
                n.goodFaithStatement != null && n.goodFaithStatement == 1,
                n.accuracyStatement != null && n.accuracyStatement == 1,
                n.signature,
                n.completeness,
                NoticeStage.valueOf(n.stage),
                instant(n.reviewedAt),
                n.reviewReason,
                instant(n.takenDownAt),
                longs(n.takenDownOfferIds),
                counter,
                instant(n.restoreDueAt),
                n.rightsHolderAction != null && n.rightsHolderAction == 1,
                n.decisionReason,
                instant(n.decidedAt));
    }

    private NoticeRow require(CaseRow c) {
        NoticeRow n = CaseType.REPORT.name().equals(c.type)
                        || CaseType.IP_NOTICE.name().equals(c.type)
                ? notices.findByNo(c.caseNo)
                : null;
        if (n == null) {
            throw new BizException(
                    CsError.CS_CASE_STATE,
                    MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", "NOTICE", c.type));
        }
        return n;
    }

    private void save(NoticeRow n, Instant now) {
        n.updatedAt = ldt(now);
        if (notices.updateGuarded(n) == 0) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        n.version = n.version + 1;
    }

    /** 给请求方发邮件：买家请求方由 CaseResolved 结案邮件覆盖，这里只发站外请求方（邮箱取 cs_contact 密文）。 */
    private void notifyRequester(CaseRow c, String template, Map<String, String> vars) {
        if (RequesterType.BUYER.name().equals(c.requesterType)) {
            return;
        }
        ContactView v = contacts.reveal(c.caseNo);
        if (v == null || v.email() == null) {
            return;
        }
        send(c.caseNo, template, v.email(), vars);
    }

    private void send(String caseNo, String template, String email, Map<String, String> vars) {
        Map<String, String> m = new LinkedHashMap<>(vars);
        m.put("caseNo", caseNo);
        try {
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    template + ":" + caseNo, template, "EMAIL", "GUEST", 0, email, m));
        } catch (RuntimeException e) {
            log.warn(
                    "notice mail not sent: caseNo={} template={} cause={}",
                    caseNo,
                    template,
                    e.getClass().getSimpleName());
        }
    }

    static List<Long> longs(String json) {
        return json == null ? List.of() : JSON.readValue(json, new TypeReference<List<Long>>() {});
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
