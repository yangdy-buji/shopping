package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.CustomerRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.SavedRow;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 支付模块的隐私处理器（一期收尾切片 F，变更 iteration-4 #398、#399，检查表 D2；机制同客服 CsPrivacyHandler，A1 #305、#306）：
 * 消费 PrivacyRequestCreated（modules 含 payment），执行后经用户模块 PrivacyTaskApi.reportTask 回执。
 * <ul>
 *   <li>EXPORT：回执已保存支付方式的张数（品牌、尾号、有效期由 web-buyer 导出时经 SavedMethodApi 汇总）；</li>
 *   <li>DELETE：账号处于法律保留时跳过并注明；否则逐张在渠道解除已保存的支付方式（Stripe detach，已解除视为成功）后删除本地记录，
 *       全部成功再把渠道客户 pay_customer 去标识（user_id → -id）。任一张解除失败回执 FAILED（已成功的照常删除，失败的保留），
 *       后台“重试”重新派发即可重跑（幂等）。支付单、交易与退款记录按 7 年法定保留，写在回执的保留说明里；渠道侧删除 Customer 随 E7。</li>
 * </ul>
 * 监听器不开事务（NOT_SUPPORTED）：渠道调用在数据库事务之外，本地写入与回执各自一个短事务（{@link PaySupport#tx}）。
 */
@Component
class PaymentPrivacyHandler {

    static final String MODULE = "payment";
    static final String BUYER = "BUYER";
    static final String RETAINED = "Payment and refund records kept 7 years (tax, accounting, chargebacks)";
    static final String HELD = "Payment data under a legal hold is kept";

    private static final Logger log = LoggerFactory.getLogger(PaymentPrivacyHandler.class);

    private final PaySupport s;
    private final SavedMethodMapper rows;
    private final ChannelPaymentApi channels;
    private final PrivacyTaskApi tasks;
    private final LegalHoldApi holds;

    PaymentPrivacyHandler(
            PaySupport s,
            SavedMethodMapper rows,
            ChannelPaymentApi channels,
            PrivacyTaskApi tasks,
            LegalHoldApi holds) {
        this.s = s;
        this.rows = rows;
        this.channels = channels;
        this.tasks = tasks;
        this.holds = holds;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PrivacyRequestCreated e) {
        if (e.modules() == null || !e.modules().contains(MODULE)) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        PrivacyTaskReport report = switch (action) {
            case EXPORT -> report(e, action, TaskStatus.DONE, null, exportCount(e.userId()), null);
            case DELETE -> erase(e);
            case CORRECT -> null;
        };
        if (report != null) {
            s.tx(st -> {
                tasks.reportTask(report);
                return null;
            });
        }
    }

    int exportCount(long userId) {
        return userId <= 0 ? 0 : rows.active(BUYER, userId).size();
    }

    PrivacyTaskReport erase(PrivacyRequestCreated e) {
        long userId = e.userId();
        if (userId <= 0) {
            return report(e, TaskAction.DELETE, TaskStatus.DONE, RETAINED, 0, null);
        }
        if (holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(userId))) {
            return report(e, TaskAction.DELETE, TaskStatus.DONE, RETAINED + "; " + HELD, 0, null);
        }
        int affected = 0;
        int failed = 0;
        for (SavedRow r : rows.allOf(BUYER, userId)) {
            if (!"DETACHED".equals(r.status)) {
                try {
                    channels.detachPaymentMethod(r.provider, r.channelPmId);
                } catch (RuntimeException ex) {
                    failed++;
                    log.warn(
                            "privacy {}: detach saved payment method {} failed: {}",
                            e.requestNo(),
                            r.id,
                            ex.getClass().getSimpleName());
                    continue;
                }
            }
            affected += s.tx(st -> rows.deleteSaved(r.id));
        }
        if (failed > 0) {
            return report(
                    e,
                    TaskAction.DELETE,
                    TaskStatus.FAILED,
                    null,
                    affected,
                    "Channel detach failed for " + failed + " saved payment method(s); retry later");
        }
        List<CustomerRow> customers = rows.customersOf(BUYER, userId);
        for (CustomerRow c : customers) {
            affected += s.tx(st -> rows.eraseCustomer(c.id, s.nowUtc()));
        }
        log.info("privacy {}: payment data erased ({} rows)", e.requestNo(), affected);
        return report(e, TaskAction.DELETE, TaskStatus.DONE, RETAINED, affected, null);
    }

    private static PrivacyTaskReport report(
            PrivacyRequestCreated e, TaskAction action, TaskStatus status, String retained, int rows, String error) {
        return new PrivacyTaskReport(e.requestNo(), MODULE, action, status, retained, rows, error);
    }
}
