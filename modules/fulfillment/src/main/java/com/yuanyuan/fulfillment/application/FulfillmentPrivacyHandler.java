package com.yuanyuan.fulfillment.application;

import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 履约模块的隐私处理器（专题“增值服务”隐私；变更 iteration-5 #284；机制同 payment / product 处理器）：消费 PrivacyRequestCreated
 * （modules 含 fulfillment），执行后经 PrivacyTaskApi.reportTask 回执。
 * <ul>
 *   <li>EXPORT：回执凭证条数（内容由 web-buyer 导出时经 BuyerServiceApi.exportProofs 汇总）；</li>
 *   <li>DELETE：账号法律保留时跳过并注明；否则删除已结束工单的完工照片、签名与定位（{@link ServiceProofPurge}）。发货与服务记录（含地址密文）
 *       按 2 年留存，写在回执的保留说明里；对象删除失败回执 FAILED，后台“重试”重跑（幂等）。</li>
 * </ul>
 * 监听器不开事务（NOT_SUPPORTED）：对象存储调用在数据库事务之外。
 */
@Component
class FulfillmentPrivacyHandler {

    static final String MODULE = "fulfillment";
    static final String RETAINED = "Shipping and service records kept for carrier claims, warranty and tax (2 years)";
    static final String KEPT_IN_USE =
            "Service photos needed for a visit in progress or a legal hold are kept until it ends";

    private static final Logger log = LoggerFactory.getLogger(FulfillmentPrivacyHandler.class);

    private final ServiceProofPurge purge;
    private final PrivacyTaskApi tasks;
    private final LegalHoldApi holds;

    FulfillmentPrivacyHandler(ServiceProofPurge purge, PrivacyTaskApi tasks, LegalHoldApi holds) {
        this.purge = purge;
        this.tasks = tasks;
        this.holds = holds;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PrivacyRequestCreated e) {
        if (e.modules() == null || !e.modules().contains(MODULE)) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        if (action == TaskAction.CORRECT) {
            return;
        }
        tasks.reportTask(action == TaskAction.EXPORT ? export(e) : erase(e));
    }

    PrivacyTaskReport export(PrivacyRequestCreated e) {
        int n = e.userId() <= 0 ? 0 : purge.countOfBuyer(e.userId());
        return report(e, TaskAction.EXPORT, TaskStatus.DONE, null, n, null);
    }

    PrivacyTaskReport erase(PrivacyRequestCreated e) {
        long userId = e.userId();
        if (userId <= 0) {
            return report(e, TaskAction.DELETE, TaskStatus.DONE, RETAINED, 0, null);
        }
        if (holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(userId))) {
            return report(e, TaskAction.DELETE, TaskStatus.DONE, RETAINED + "; " + KEPT_IN_USE, 0, null);
        }
        ServiceProofPurge.Result r = purge.eraseOfBuyer(userId);
        log.info(
                "privacy {}: service proofs deleted={}, kept={}, failed={}",
                e.requestNo(),
                r.deleted(),
                r.kept(),
                r.failed());
        if (r.failed() > 0) {
            return report(
                    e,
                    TaskAction.DELETE,
                    TaskStatus.FAILED,
                    null,
                    r.deleted(),
                    "Object delete failed for " + r.failed() + " service proof(s); retry later");
        }
        String retained = r.kept() > 0 ? RETAINED + "; " + KEPT_IN_USE : RETAINED;
        return report(e, TaskAction.DELETE, TaskStatus.DONE, retained, r.deleted(), null);
    }

    private static PrivacyTaskReport report(
            PrivacyRequestCreated e, TaskAction action, TaskStatus status, String retained, int rows, String error) {
        return new PrivacyTaskReport(e.requestNo(), MODULE, action, status, retained, rows, error);
    }
}
