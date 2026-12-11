package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.InquiryRow;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository.Row;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 后台商机。写方法都先锁商机行再判可见、动作、版本（{@link OpportunityAccess}），更新再按 version 条件更新。
 * 加锁顺序：公司 → 联系人 → 原商机 → 保留商机 → 报价。
 *
 * <p>本类是事务边界与对外入口：查询在 {@link OpportunityQueries}、动作在 {@link OpportunityActions}、合并在 {@link OpportunityMerger}（iteration-5 #883）。
 */
@Service("b2bOpportunityService")
class OpportunityService implements OpportunityAdminApi {

    static final int REASON = 500;
    static final int NOTE = 4000;
    static final int TRANSFER_NOTE = 1000;

    private final OpportunityAdminRepository repo;
    private final OpportunityAccess access;
    private final InquiryService inquiryService;
    private final ContactRepository contacts;
    private final AttachmentRepository attachments;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final OpportunityQueries queries;
    private final OpportunityActions actions;
    private final OpportunityMerger merger;

    OpportunityService(
            OpportunityAdminRepository repo,
            OpportunityAccess access,
            InquiryService inquiryService,
            ContactRepository contacts,
            AttachmentRepository attachments,
            StaffDirectory staff,
            B2bSecrets secrets,
            OpportunityQueries queries,
            OpportunityActions actions,
            OpportunityMerger merger) {
        this.repo = repo;
        this.access = access;
        this.inquiryService = inquiryService;
        this.contacts = contacts;
        this.attachments = attachments;
        this.staff = staff;
        this.secrets = secrets;
        this.queries = queries;
        this.actions = actions;
        this.merger = merger;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public PageResult<OpportunityRow> search(OpportunityQuery query, B2bViewer viewer, PageQuery page) {
        return queries.search(query, viewer, page);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExportRow> export(OpportunityQuery query, B2bViewer viewer, int limit, boolean plainContact) {
        return queries.export(query, viewer, limit, plainContact);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> todoCounts(B2bViewer viewer) {
        return queries.todoCounts(viewer);
    }

    @Override
    @Transactional(readOnly = true)
    public OpportunityDetail get(String opportunityNo, B2bViewer viewer) {
        return queries.get(opportunityNo, viewer);
    }

    // ---------------------------------------------------------------- 动作

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void changeStatus(String opportunityNo, int version, OpportunityStatus to, String reason, B2bViewer viewer) {
        actions.changeStatus(opportunityNo, version, to, reason, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reopen(String opportunityNo, int version, String reason, B2bViewer viewer) {
        actions.reopen(opportunityNo, version, reason, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void claim(String opportunityNo, int version, B2bViewer viewer) {
        actions.claim(opportunityNo, version, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void transfer(String opportunityNo, int version, long staffId, String note, B2bViewer viewer) {
        actions.transfer(opportunityNo, version, staffId, note, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void addNote(String opportunityNo, String text, B2bViewer viewer) {
        actions.addNote(opportunityNo, text, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void scheduleFollowUp(String opportunityNo, int version, Instant at, B2bViewer viewer) {
        actions.scheduleFollowUp(opportunityNo, version, at, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void merge(String keepNo, int keepVersion, String sourceNo, B2bViewer viewer) {
        merger.merge(keepNo, keepVersion, sourceNo, viewer);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public InquiryReceipt createManual(ManualInquiryCommand c, B2bViewer viewer) {
        Long owner = viewer.lead() ? c.ownerId() : (Long) viewer.staffId();
        if (viewer.lead() && owner != null && staff.roster().owner(owner).isEmpty()) {
            throw new BizException(B2bError.B2B_STAFF_NOT_ASSIGNABLE);
        }
        return inquiryService.submit(
                new SubmitInquiryCommand(
                        c.requestId(),
                        InquirySource.MANUAL,
                        c.type(),
                        c.company(),
                        c.contactName(),
                        c.email(),
                        c.phone(),
                        c.market(),
                        c.quantityNote(),
                        c.message(),
                        c.productNote(),
                        c.listingSlugs(),
                        List.of(),
                        c.language(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null),
                new InquiryService.Manual(viewer.staffId(), owner));
    }

    @Override
    @Transactional
    public ContactReveal reveal(String opportunityNo, Long contactId, B2bViewer viewer) {
        Row o = access.find(opportunityNo, viewer);
        if (o.mergedInto() != null) {
            // 询盘与联系人都在保留的一条上
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        long id = contactId == null ? o.contactId() : contactId;
        List<InquiryRow> rows = repo.inquiries(o.id());
        if (id != o.contactId() && rows.stream().noneMatch(r -> r.contactId() == id)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        ContactRow c = contacts.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (anonymized(c)) {
            throw new BizException(B2bError.B2B_CONTACT_ANONYMIZED);
        }
        Map<String, Map<String, String>> diffs = new LinkedHashMap<>();
        for (InquiryRow r : rows) {
            Map<String, String> d = r.contactId() == id ? queries.diff(r) : Map.of();
            if (!d.isEmpty()) {
                diffs.put(r.inquiryNo(), d);
            }
        }
        return new ContactReveal(
                id,
                secrets.decrypt(c.nameCipher()),
                secrets.decrypt(c.emailCipher()),
                secrets.decrypt(c.phoneCipher()),
                OpportunityFormat.blankToNull(c.companyName()),
                diffs);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireAttachment(String opportunityNo, long attachmentId, B2bViewer viewer) {
        Row o = access.find(opportunityNo, viewer);
        attachments
                .findBound(attachmentId)
                .filter(a -> a.opportunityNo().equals(o.opportunityNo()))
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
    }

    static boolean anonymized(ContactRow c) {
        return "ANONYMIZED".equals(c.status());
    }
}
