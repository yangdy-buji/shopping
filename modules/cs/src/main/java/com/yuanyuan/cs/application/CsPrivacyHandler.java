package com.yuanyuan.cs.application;

import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 客服模块的隐私处理器（隐私与合规“各领域改动 · 客服”；一期收尾 A1，设计变更 iteration-4 #306）：消费 PrivacyRequestCreated，
 * 执行后经用户模块 PrivacyTaskApi.reportTask 回执（同一事务）。
 * <ul>
 *   <li>EXPORT：统计该买家的工单与按邮箱哈希关联的站外联系记录（导出内容由 web-buyer 按 BuyerCaseApi 汇总）；</li>
 *   <li>DELETE：账号或工单处于法律保留（legal_hold 表或工单 legal_hold = 1）时跳过并注明；否则匿名化该买家工单的标题与时间线正文、
 *       匿名化投诉与举报明细（complaint、report_notice 的请求方文字、证据键、签名与反通知方信息；侵权通知工单默认法律保留而跳过）、
 *       事务提交后删除投诉证据对象（变更 iteration-5 #185；失败只记日志，生产桶的生命周期规则兜底）、
 *       删除同一邮箱哈希的站外联系方式（cs_contact），事务提交后通知外部客服工具删除关联会话（失败只记日志）。
 *       赔付单属财务记录，按 7 年保留。</li>
 * </ul>
 */
@Component
class CsPrivacyHandler {

    static final String REDACTED = "[removed at customer request]";
    static final String RETAINED = "Compensation records are kept 7 years for accounting";
    static final String HELD = "Support records under a legal hold are kept";

    private static final Logger log = LoggerFactory.getLogger(CsPrivacyHandler.class);
    private static final JsonMapper EVIDENCE_JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final GuestContacts contacts;
    private final PrivacyTaskApi tasks;
    private final LegalHoldApi holds;
    private final SupportToolApi tools;
    private final Clock clock;
    private final ObjectProvider<ObjectStorage> storage;

    CsPrivacyHandler(
            JdbcClient jdbc,
            GuestContacts contacts,
            PrivacyTaskApi tasks,
            LegalHoldApi holds,
            SupportToolApi tools,
            Clock clock,
            ObjectProvider<ObjectStorage> storage) {
        this.jdbc = jdbc;
        this.contacts = contacts;
        this.tasks = tasks;
        this.holds = holds;
        this.tools = tools;
        this.clock = clock;
        this.storage = storage;
    }

    @ApplicationModuleListener
    void on(PrivacyRequestCreated e) {
        if (e.modules() == null || !e.modules().contains("cs")) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        PrivacyTaskReport report = switch (action) {
            case EXPORT ->
                new PrivacyTaskReport(e.requestNo(), "cs", action, TaskStatus.DONE, null, exportCount(e), null);
            case DELETE -> erase(e);
            case CORRECT -> null;
        };
        if (report != null) {
            tasks.reportTask(report);
        }
    }

    int exportCount(PrivacyRequestCreated e) {
        int n = buyerCases(e.userId()).size();
        if (e.emailHash() != null) {
            n += contacts.casesOf(e.emailHash()).size();
        }
        return n;
    }

    PrivacyTaskReport erase(PrivacyRequestCreated e) {
        if (holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(e.userId()))) {
            return new PrivacyTaskReport(e.requestNo(), "cs", TaskAction.DELETE, TaskStatus.DONE, HELD, 0, null);
        }
        Set<String> caseNos = new LinkedHashSet<>(buyerCases(e.userId()));
        if (e.emailHash() != null) {
            caseNos.addAll(contacts.casesOf(e.emailHash()));
        }
        int rows = 0;
        boolean skipped = false;
        List<String> erased = new ArrayList<>();
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        for (String caseNo : caseNos) {
            if (caseHeld(caseNo)) {
                skipped = true;
                continue;
            }
            rows += anonymizeCase(caseNo, now);
            contacts.delete(caseNo);
            erased.add(caseNo);
        }
        deleteConversationsAfterCommit(erased);
        String retained = skipped ? RETAINED + "; " + HELD : RETAINED;
        return new PrivacyTaskReport(e.requestNo(), "cs", TaskAction.DELETE, TaskStatus.DONE, retained, rows, null);
    }

    /** 匿名化一张工单：标题与时间线正文置为固定文本（状态、时间与结案码保留，供统计与审计）。 */
    int anonymizeCase(String caseNo, LocalDateTime now) {
        deleteEvidenceAfterCommit(caseNo);
        int n = jdbc.sql("UPDATE cs_case SET subject = :r, satisfaction_comment = NULL, resolution_summary = NULL,"
                        + " version = version + 1, updated_at = :now WHERE case_no = :no")
                .param("r", REDACTED)
                .param("now", now)
                .param("no", caseNo)
                .update();
        n += jdbc.sql(
                        "UPDATE cs_case_event SET content = :r WHERE case_no = :no AND content IS NOT NULL AND content <> :r")
                .param("r", REDACTED)
                .param("no", caseNo)
                .update();
        // 投诉与举报明细（迭代 5 切片 5D，data_inventory 2901 / 2902）：请求方写的文字、证据键、签名与反通知方信息；裁决结论与阶段保留
        n += jdbc.sql("UPDATE complaint SET description = :r, evidence = NULL, version = version + 1, updated_at = :now"
                        + " WHERE case_no = :no AND description <> :r")
                .param("r", REDACTED)
                .param("now", now)
                .param("no", caseNo)
                .update();
        n += jdbc.sql(
                        "UPDATE report_notice SET description = NULL, work_description = :r, infringing_urls = NULL,"
                                + " signature = NULL, counter_notice = NULL, counter_contact_cipher = NULL, version = version + 1,"
                                + " updated_at = :now WHERE case_no = :no AND (work_description IS NULL OR work_description <> :r)")
                .param("r", REDACTED)
                .param("now", now)
                .param("no", caseNo)
                .update();
        return n;
    }

    boolean caseHeld(String caseNo) {
        Integer flag = jdbc.sql("SELECT legal_hold FROM cs_case WHERE case_no = :no")
                .param("no", caseNo)
                .query(Integer.class)
                .optional()
                .orElse(0);
        return flag == 1 || holds.isHeld(LegalHoldApi.SCOPE_CASE, caseNo);
    }

    private List<String> buyerCases(long userId) {
        if (userId <= 0) {
            return List.of();
        }
        return jdbc.sql("SELECT case_no FROM cs_case WHERE requester_type = 'BUYER' AND requester_id = :id"
                        + " ORDER BY created_at LIMIT 1000")
                .param("id", userId)
                .query(String.class)
                .list();
    }

    /** 证据键随匿名化置空，要在置空前读出；只删 cs/complaint/ 前缀（与签发、签名口径一致）。 */
    private void deleteEvidenceAfterCommit(String caseNo) {
        ObjectStorage st = storage.getIfAvailable();
        if (st == null) {
            return;
        }
        List<String> keys = new ArrayList<>();
        jdbc.sql("SELECT evidence FROM complaint WHERE case_no = :no AND evidence IS NOT NULL")
                .param("no", caseNo)
                .query(String.class)
                .list()
                .forEach(j -> keys.addAll(EVIDENCE_JSON.readValue(j, new TypeReference<List<String>>() {})));
        if (keys.isEmpty()) {
            return;
        }
        afterCommit(() -> {
            for (String key : keys) {
                if (!key.startsWith("cs/complaint/") || key.contains("..")) {
                    continue;
                }
                try {
                    st.delete(key);
                } catch (RuntimeException ex) {
                    log.warn(
                            "complaint evidence delete failed: case={} cause={}",
                            caseNo,
                            ex.getClass().getSimpleName());
                }
            }
        });
    }

    private void deleteConversationsAfterCommit(List<String> caseNos) {
        if (caseNos.isEmpty()) {
            return;
        }
        List<String[]> bindings = new ArrayList<>();
        for (String caseNo : caseNos) {
            jdbc.sql("SELECT provider, external_ticket_id FROM cs_external_binding WHERE case_no = :no")
                    .param("no", caseNo)
                    .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                    .list()
                    .forEach(bindings::add);
        }
        if (bindings.isEmpty()) {
            return;
        }
        afterCommit(() -> {
            for (String[] b : bindings) {
                try {
                    tools.deleteConversation(b[0], b[1]);
                } catch (RuntimeException ex) {
                    log.warn(
                            "support tool deleteConversation failed: provider={} cause={}",
                            b[0],
                            ex.getClass().getSimpleName());
                }
            }
        });
    }

    private static void afterCommit(Runnable call) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    call.run();
                }
            });
        } else {
            call.run();
        }
    }
}
