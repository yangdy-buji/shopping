package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.PrivacyRequestMapper;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务回执与自动完成（变更 iteration-4 #305、#307）：各模块回执写 privacy_task（只从 PENDING / FAILED 迁出）；全部任务结清
 * （DONE / NOT_APPLICABLE）时条件更新请求为 COMPLETED（IN_PROGRESS → COMPLETED 只成功一次），汇总保留例外为完成说明，
 * 并给买家发完成通知（删除请求的账号邮箱已去标识化，注销确认在去标识化前已发出，这里不再发）。
 */
@Service
class PrivacyTaskService implements PrivacyTaskApi, LegalHoldApi {

    /** privacy_request.completion_note 的列长（V202612224901；变更 iteration-5 #280）。 */
    static final int NOTE_MAX = 4000;

    private static final String RETAINED_PREFIX = "Some information was kept as required or permitted by law: ";

    private final PrivacyStore store;
    private final PrivacyRequestMapper requests;
    private final UserMapper users;
    private final PrivacyMails mails;

    PrivacyTaskService(PrivacyStore store, PrivacyRequestMapper requests, UserMapper users, PrivacyMails mails) {
        this.store = store;
        this.requests = requests;
        this.users = users;
        this.mails = mails;
    }

    @Override
    @Transactional
    public void reportTask(PrivacyTaskReport r) {
        if (r == null
                || r.requestNo() == null
                || r.module() == null
                || r.action() == null
                || r.status() == null
                || r.status() == TaskStatus.PENDING) {
            throw new BizException(UserError.PRIVACY_INPUT_INVALID);
        }
        // 同一请求的回执串行化（各模块并发回执时，后提交者能读到先提交者的结果并完成请求）
        store.lockRequest(r.requestNo());
        store.report(
                r.requestNo(),
                r.module(),
                r.action().name(),
                r.status().name(),
                r.retainedReason(),
                r.affectedRows(),
                r.status() == TaskStatus.FAILED ? r.error() : null);
        completeIfSettled(r.requestNo(), null, null);
    }

    /**
     * 全部任务结清时完成请求；返回是否由本次调用完成。
     *
     * @param note 人工完成时的说明（为空则汇总保留例外）
     * @param handlerId 人工完成的运营账号
     */
    boolean completeIfSettled(String requestNo, String note, Long handlerId) {
        if (!store.allSettled(requestNo)) {
            return false;
        }
        PrivacyRequestRow row = requests.selectOne(new QueryWrapper<PrivacyRequestRow>().eq("request_no", requestNo));
        if (row == null || !PrivacyRequestStatus.IN_PROGRESS.name().equals(row.status)) {
            return false;
        }
        String summary = note != null && !note.isBlank() ? note : retainedSummary(requestNo);
        java.time.LocalDateTime now = store.now();
        int n = requests.update(
                null,
                new UpdateWrapper<PrivacyRequestRow>()
                        .set("status", PrivacyRequestStatus.COMPLETED.name())
                        .set("completed_at", now)
                        .set("completion_note", PrivacyStore.truncate(summary, NOTE_MAX))
                        .set(handlerId != null, "handler_id", handlerId)
                        .set("updated_at", now)
                        .setSql("version = version + 1")
                        .eq("request_no", requestNo)
                        .eq("status", PrivacyRequestStatus.IN_PROGRESS.name()));
        if (n == 0) {
            return false;
        }
        row.status = PrivacyRequestStatus.COMPLETED.name();
        row.completedAt = now;
        row.completionNote = PrivacyStore.truncate(summary, NOTE_MAX);
        if (!PrivacyRequestType.DELETE.name().equals(row.type) && row.subjectUserId != null) {
            UserRow u = users.selectById(row.subjectUserId);
            if (u != null && u.email != null) {
                mails.completed(row, u.id, u.email);
            }
        }
        return true;
    }

    /** 保留例外摘要（英文，进入完成通知）：去重后的各任务保留原因。 */
    String retainedSummary(String requestNo) {
        Set<String> reasons = new LinkedHashSet<>();
        for (PrivacyStore.TaskRow t : store.tasks(requestNo)) {
            if (t.retainedReason() != null && !t.retainedReason().isBlank()) {
                reasons.add(t.retainedReason().trim());
            }
        }
        return summaryOf(reasons);
    }

    /** 回执不能出现半句：超过列长时按整条原因取舍（内容太多只会少列后面的原因，不会截断句子）。 */
    static String summaryOf(Set<String> reasons) {
        if (reasons.isEmpty()) {
            return null;
        }
        StringBuilder out = new StringBuilder(RETAINED_PREFIX);
        boolean first = true;
        for (String reason : reasons) {
            int extra = reason.length() + (first ? 0 : 2);
            if (out.length() + extra > NOTE_MAX) {
                break;
            }
            out.append(first ? "" : "; ").append(reason);
            first = false;
        }
        return out.toString();
    }

    @Override
    public boolean isHeld(String scopeType, String scopeId) {
        if (scopeType == null || scopeId == null || scopeId.isBlank()) {
            return false;
        }
        return store.isHeld(scopeType, scopeId);
    }
}
