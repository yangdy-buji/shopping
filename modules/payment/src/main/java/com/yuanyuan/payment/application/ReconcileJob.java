package com.yuanyuan.payment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.LocalDate;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 渠道日对账任务 payment.reconcile（worker，每天 UTC 03:00，对前一 UTC 日，微信支付对前两日见 {@link #lagDays}；切片 P A18，变更 iteration-4 #363）。逻辑见 {@link ReconcileService}。
 * 渠道拉取失败时批次记 FAILED、不写心跳（心跳超时告警），次日或后台手动重跑；同一天重跑幂等。
 * 功能开关按渠道（默认关闭，变更 #368、iteration-5 #108）：stripe 看 {@link #FLAG}，paypal 看 payment.reconcile.paypal，wechatpay 看 payment.reconcile.wechatpay（cn-#30），
 * alipay 看 payment.reconcile.alipay（cn-#32）；
 * 模拟服务只有样例或局部数据，dev / staging 打开会产生无意义的差异；全部关闭时只写心跳。
 */
@Component
@Profile("worker")
class ReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);
    static final String NAME = "payment.reconcile";
    static final String FLAG = "payment.reconcile";

    /** 渠道各自的开关（迭代 5 切片 5E，变更 iteration-5 #108）：stripe 沿用 payment.reconcile，其他渠道为 payment.reconcile.{provider}。 */
    static String flagOf(String provider) {
        return CheckoutPaymentService.STRIPE.equals(provider) ? FLAG : FLAG + "." + provider;
    }

    /**
     * 对账日距今几天（UTC）：缺省 1（前一 UTC 日）。微信支付 2（cn-#30）：UTC 日 D 要用北京日 D + 1 的账单，它在北京时间 D + 2 的 10 点
     * （UTC D + 2 02:00）后才生成，03:00 跑时只有 D 之前的日子取得齐。支付宝同理（按北京日出账，cn-#32）。
     */
    static int lagDays(String provider) {
        return CheckoutPaymentService.WECHATPAY.equals(provider) || CheckoutPaymentService.ALIPAY.equals(provider)
                ? 2
                : 1;
    }

    private final ReconcileService reconcile;
    private final PaySupport s;
    private final JobHeartbeat heartbeat;
    private final FeatureFlags flags;

    ReconcileJob(ReconcileService reconcile, PaySupport s, JobHeartbeat heartbeat, FeatureFlags flags) {
        this.reconcile = reconcile;
        this.s = s;
        this.heartbeat = heartbeat;
        this.flags = flags;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "UTC")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        LocalDate today = LocalDate.ofInstant(s.now(), ZoneOffset.UTC);
        boolean ok = true;
        for (String provider : new java.util.TreeSet<>(ReconcileService.PROVIDERS)) {
            if (!flags.isOn(flagOf(provider))) {
                log.info("payment.reconcile {} skipped: feature flag {} is off", provider, flagOf(provider));
                continue;
            }
            LocalDate day = today.minusDays(lagDays(provider));
            try {
                reconcile.runReconcile(provider, day);
            } catch (BizException e) {
                ok = false;
                log.error("payment.reconcile {} {} failed: {}", provider, day, e.code());
            } catch (RuntimeException e) {
                // 非业务异常（数据库、渠道返回解析等）也只算这一家失败：不拦后面的渠道，不报心跳（任务告警会响）。
                // 只记异常类名，消息里可能带渠道返回的原文
                ok = false;
                log.error(
                        "payment.reconcile {} {} failed: {}",
                        provider,
                        day,
                        e.getClass().getSimpleName());
            }
        }
        if (ok) {
            heartbeat.success(NAME);
        }
    }
}
