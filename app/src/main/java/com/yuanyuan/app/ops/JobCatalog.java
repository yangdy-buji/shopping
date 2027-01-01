package com.yuanyuan.app.ops;

import com.yuanyuan.config.api.JobOpsApi;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * worker 上的定时任务清单（管理后台 #16，变更 iteration-5 #241）：与 {@link JobScheduleMetrics} 同样按 {@code @Scheduled} +
 * {@code @SchedulerLock} 扫描，启动时登记到 job_status，供 web 角色的大盘读取。
 */
@Component
@Profile("worker")
class JobCatalog {

    private static final Logger log = LoggerFactory.getLogger(JobCatalog.class);

    /**
     * 手动执行白名单（代码评审维护，新任务默认不可手动）：都是扫表 + 读时判定、与调度同一入口、可安全重跑的任务。
     * 不开放：事件发布登记的补投与清理（运维用 runbook）、留存清理与匿名化（不可逆，只按日历执行）、部署引导。
     */
    static final Set<String> MANUAL_ALLOWED = Set.of(
            "product.price-schedule",
            "product.price-daily",
            "inventory.stock-velocity",
            "search.rebuild-index.daily",
            "payment.pending-txn-query",
            "payment.pending-refund-query",
            "payment.event-backfill",
            "payment.channel-event-retry",
            "payment.reconcile",
            "payment.dispute-evidence-reminder",
            "payment.shipping-info-upload",
            "payment.seller-reversal-retry", // 多商家 #1068：同一单号重发，渠道侧只成功一次
            "invoice.issue", // 中国站 cn-#39：扫到期记录提交与查询，服务商按请求号幂等
            "trade.pay-timeout-close",
            "trade.auto-complete",
            "trade.tax-recalc",
            "trade.recall-notice",
            "trade.unpaid-quota-reconcile",
            "trade.limit-count-reconcile",
            "trade.payment-biz-code-backfill", // 平台 SPI A4：只写空值行，幂等
            "merchant.profile-review", // 多商家 #1069：每轮只提醒两次，已暂停的不再处理
            "settlement.seller-payout", // 多商家 #1068：同一结算单只转一次
            "settlement.seller-bill", // 多商家 #1064：已出过的月份不重复
            "analytics.daily-channel-stats", // 平台 SPI K3：整日重算汇总，幂等
            "analytics.event-forward", // 平台 SPI K2：转发到期的发件箱事件，事件按 uuid 去重，幂等
            "aftersale.timeout",
            "aftersale.compensate",
            "fulfillment.auto-label",
            "fulfillment.ship-overdue",
            "fulfillment.delay-consent",
            "fulfillment.tracking-poll",
            "fulfillment.package-lost",
            "fulfillment.pickup-check",
            "fulfillment.void-retry",
            "fulfillment.label-file-fetch",
            "fulfillment.actual-shipping-cost",
            "fulfillment.virtual-retry",
            "fulfillment.voucher-expire",
            "fulfillment.voucher-expiry-remind",
            "promotion.coupon-expiry",
            "promotion.issue-batches",
            "cs.case-auto-close",
            "cs.notice-restore-due",
            "cs.case-sla", // 条件更新防重复升级，重跑不重复发信
            "cs.biz-code-backfill", // 平台 SPI A6：只写 biz_code 为空串的工单，幂等
            "settlement.biz-code-backfill", // 平台 SPI A6：只写 biz_code 为空串的凭证，幂等，不动分录
            "product.tag-expiry", // 到期清理，幂等
            "product.tag-rule-apply", // 规则改完想立刻生效
            "product.compliance-inspection", // 发布新规则后立刻巡检；命中相同不重复开案
            "report.consistency-check",
            "report.amount-check",
            "report.recon-summary",
            "report.inventory-recon",
            "notification.abandoned-cart",
            "product.review-invite",
            // 验收修复 B（变更 iteration-5 #329）：都是扫表 + 按状态推进，重跑不重复发信
            // 切片 G（变更 iteration-5 #526、#525）
            "search.cms-effective-sweep", // 到点通告，条件更新防重复
            "notification.policy-update-dispatch", // 想立刻推进一批；发送日志去重，额度不变
            "search.sitemap-generate", // 商品或帮助页发布后想立刻进 sitemap，不等 15 分钟
            "search.sitemap-reconcile", // 校对，只修正差异
            "search.merchant-feed-generate", // 商品 feed（K4）：改价或下架后想立刻刷新文件，不等整点
            "search.merchant-feed-reconcile", // 校对，只补漏与清理离线超过 30 天的条目
            "search.suggest-sync", // 同步联想词，幂等
            "search.hot-terms", // 重算热词，幂等
            "fulfillment.slot-hold-expire", // 释放到期时段占用，条件更新
            "fulfillment.service-dispatch", // 服务方恢复后立即重试派单，条件更新
            "fulfillment.labeled-not-shipped", // 只读告警类扫描
            "product.review-expire", // 过期资格置 EXPIRED，幂等
            "user.stock-alert-dispatch", // 波次按状态推进，发送日志去重
            "supply.po-submit", // 平台 SPI S3：认领 + 条件更新，供应商按采购单号幂等
            "supply.inbox-consume", // 收件箱按去重键与状态推进，重跑只处理未处理的
            "supply.po-cancel", // 取消请求按状态推进，条件更新
            "supply.po-reconcile", // 对账只补推进与补发缺失事件，按运单号幂等
            "supply.webhook-health", // 只重新登记回调与开工单（未结工单去重）
            "supply.stock-pull", // 想立刻补拉库存；游标按热度分层，同步按请求号幂等
            "supply.sla-check", // 工单与延迟事件按未结工单去重
            "supply.claim-sync", // 平台 SPI S9：状态只前进、结算事件只发一次
            "supply.claim-deadline", // 同一索赔只开一张截止工单
            "supply.wallet-statement", // 流水按 (连接, 流水号) upsert，差异按唯一键
            "supply.wallet-watermark", // 工单按未结去重，恢复后自动关闭
            "fulfillment.supplier-handoff", // 平台 SPI S6：行锁内复核 + 供应链按发货单号幂等建采购单
            "fulfillment.dropship-delivery-check", // 平台 SPI S8：签收轨迹写入幂等（同一状态不重复推进），待办只在为空时置
            "fulfillment.instant-riders", // 即时配送：叫骑手前条件更新占用，结果不明的不重叫
            "fulfillment.pickup-expiry", // 门店自提：锁发货单后复核，提醒与到期各只处理一次
            "user.staff-reconcile", // 员工对账（变更 5-#785）：Passport 侧改完想立刻生效；applyMember 幂等
            "selection.signal-collect", // 平台 SPI X1：信号按来源、业务日、去重键唯一，采集记录覆盖，同一天重跑幂等
            "selection.pipeline", // 平台 SPI X2：按业务日断点续跑，当天完成后再跑直接结束；同一输入结果可重复
            "selection.listing-flow", // 平台 SPI X3：一键上架按步骤断点续跑，每步幂等（决策 id + 步骤），已完成的步骤不重做
            "selection.review-cards", // 平台 SPI X4：复盘卡片按商品 × 周期唯一，已生成的周期不重做；缺货起点按当前可售数覆盖
            "selection.hit-rate", // 平台 SPI X4：只回填还没有结果的行，月度汇总整体重算，重跑幂等
            "agent.ai-batch-poll", // 平台 SPI N1：只查到期批次，结束用条件更新防重复入账与重复发事件
            "agent.asset-rehost", // 平台 SPI G1b：想立刻补转存；认领与回写条件更新，对象按内容寻址，重跑幂等
            "agent.daily-digest", // 平台 SPI N3：经营日报，发送按 digest:<业务日>:<员工 id> 幂等，同一天重跑不重复发信
            "agent.review-moderate-scan", // 平台 SPI AI1：评价按 review.moderate:<评价 id> 幂等，提交过的不再调 AI
            "agent.supply-triage-scan", // 平台 SPI AI1：工单按 supply.triage:<工单 id> 幂等，提交过的不再调 AI
            "agent.recon-explain-scan", // 平台 SPI AI1：差异按 recon.explain:<差异 id> 幂等，提交过的不再调 AI
            "agent.supply-claim-scan", // 平台 SPI AI1 动作 21：索赔按 supply.claim:<索赔号> 幂等，提交过的不再调 AI
            "agent.patrol", // 平台 SPI AI1：同一规则同一对象 7 天内不重复写收件箱，重跑不重复
            "agent.promotion-plan", // 平台 SPI AI1：方案按 promotion.plan:<业务周一> 幂等，同一周重跑不重复
            "growth.publish-due", // 平台 SPI G3：认领与回写带租约的条件更新，发布按变体 id 幂等（先查后发），重跑不重复发帖
            "growth.metrics-pull", // 平台 SPI G3：按变体与业务日覆盖写，同日重跑幂等
            "b2b.site-publish", // B2B 站点：只处理已排队或已到期的发布，条件更新认领，内容没变跳过
            "b2b.site-live-check", // B2B 站点：只读站点版本，条件更新
            "chat.route", // 聊天路由：锁行后复核截止时间，重跑安全
            "chat.mail", // 聊天邮件：条件更新认领后发，去重间隔内不重复
            "chat.summary"); // 聊天总结：条件更新认领，有新消息才重做

    /**
     * 不开放手动执行的任务与理由（变更 iteration-5 #329）。新任务必须进 {@link #MANUAL_ALLOWED} 或这里，
     * 否则 app 的 ScheduledJobGuardTest 失败。
     */
    static final Map<String, String> MANUAL_DENIED = Map.ofEntries(
            Map.entry("events.purge-completed", "事件发布登记清理，不可逆，只按日历执行"),
            Map.entry("system.job-run-purge", "运行记录清理，不可逆"),
            Map.entry("notification.send-log-sweep", "把卡住的发送记录收尾，每轮自动跑，没有手动补做的需要"),
            Map.entry("notification.sync-send-retry", "同步邮件重投，每分钟自动跑，手动触发不会更快（按退避到期才发）"),
            Map.entry("search.cluster-probe", "只探测集群健康，手动跑没有意义"),
            Map.entry("events.resubmit-incomplete", "补投，运维按 runbook 处理，手动触发可能放大故障"),
            Map.entry("search.index-bootstrap", "部署引导，只在首次运行有意义"),
            Map.entry("chat.retention", "聊天留存删除与匿名化，不可逆，只按日历执行"),
            Map.entry("cs.retention-anonymize", "留存匿名化，不可逆"),
            Map.entry("fulfillment.label-batch-purge", "清理，不可逆"),
            Map.entry("fulfillment.service-proof-retention", "留存删除，不可逆"),
            Map.entry("fulfillment.address-retention", "地址到期匿名化，不可逆"),
            Map.entry("inventory.purge-tombstones", "清理，不可逆"),
            Map.entry("notification.retention-purge", "留存删除，不可逆"),
            Map.entry("risk.purge-decisions", "留存删除，不可逆"),
            Map.entry("analytics.touchpoint-purge", "留存删除，不可逆"),
            Map.entry("analytics.event-outbox-purge", "清理，不可逆"),
            Map.entry("user.buyer-asset-retention", "留存删除，不可逆"),
            Map.entry("user.privacy-retention", "留存删除，不可逆"),
            Map.entry("channel-payment.webhook-inbox-retention", "入站载荷到期清理，不可逆"),
            Map.entry("channel-logistics.webhook-inbox-retention", "入站载荷到期清理，不可逆"),
            Map.entry("channel-open.webhook-inbox-retention", "入站载荷到期清理，不可逆"),
            Map.entry("events.consumed-retention", "消费记录到期清理，不可逆"),
            Map.entry("payment.channel-event-retention", "渠道事件到期清理，不可逆"),
            Map.entry("supply.inbox-retention", "入站消息到期清理，不可逆"),
            Map.entry("fulfillment.claim-deadline", "理赔截止提醒，重跑可能重复发信"),
            Map.entry("fulfillment.service-schedule", "按天扫表发待预约提醒与超期取消，取消不可逆，只按日历执行"),
            Map.entry("fulfillment.service-visit-remind", "提醒按时段窗口发送，手动提前触发会早发"),
            Map.entry("fulfillment.provider-license", "提醒按到期日发送，没有手动补做的需要"),
            Map.entry("product.listing-review-deadline", "超时告警每次带新事件号，手动重跑会重复发信"),
            Map.entry("user.open-api-key-housekeeping", "提醒与到期清扫，日频足够，没有手动补做的需要"),
            Map.entry("user.privacy-due-reminder", "法定时限提醒，重跑会重复发信"),
            Map.entry("user.audit-retention", "审计日志到期删除，不可逆"),
            Map.entry("agent.ai-call-purge", "AI 调用审计到期删除，不可逆"),
            Map.entry("b2b.attachment-purge", "未引用附件与过期令牌清理，不可逆"),
            Map.entry("b2b.follow-remind", "每 10 分钟自动跑，手动触发会提前发提醒信"),
            Map.entry("b2b.retention", "留存到期匿名化，不可逆"));

    private final ConfigurableListableBeanFactory beans;
    private final Environment env;
    private final JobOpsApi jobs;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    JobCatalog(ConfigurableListableBeanFactory beans, Environment env, JobOpsApi jobs) {
        this.beans = beans;
        this.env = env;
        this.jobs = jobs;
    }

    /** @param schedule 展示用（cron + 时区，或固定间隔） */
    record Entry(String job, Object bean, Method method, String schedule, Duration period, String lockAtMostFor) {
        /** 经代理调用：运行结果拦截器与方法上的 ShedLock 拦截器都生效（本线程已持同名锁时 ShedLock 放行）。 */
        void invoke() throws InvocationTargetException, IllegalAccessException {
            Method target = AopUtils.selectInvocableMethod(method, bean.getClass());
            ReflectionUtils.makeAccessible(target);
            target.invoke(bean);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void register() {
        for (String name : beans.getBeanNamesForType(Object.class, false, false)) {
            Class<?> type = beans.getType(name, false);
            if (type == null) {
                continue;
            }
            ReflectionUtils.doWithMethods(ClassUtils.getUserClass(type), m -> {
                Map.Entry<String, Duration> job = JobScheduleMetrics.job(m, env);
                if (job != null && m.getParameterCount() == 0) {
                    entries.computeIfAbsent(
                            job.getKey(),
                            k -> new Entry(k, beans.getBean(name), m, schedule(m), job.getValue(), lockAtMost(m)));
                }
            });
        }
        List<JobOpsApi.JobRegistration> regs = new ArrayList<>();
        entries.values()
                .forEach(e -> regs.add(new JobOpsApi.JobRegistration(
                        e.job(), e.schedule(), e.period().toSeconds(), MANUAL_ALLOWED.contains(e.job()))));
        try {
            jobs.register(regs);
            log.info("job catalog registered: {}", regs.size());
        } catch (RuntimeException e) {
            // 登记失败不阻止 worker 启动：大盘落后于代码，任务照跑
            log.warn("job catalog registration failed: cause={}", e.getClass().getSimpleName());
        }
    }

    Entry find(String job) {
        return entries.get(job);
    }

    private String schedule(Method m) {
        return MergedAnnotations.from(m).stream(Scheduled.class)
                .map(a -> a.synthesize())
                .map(s -> {
                    String cron = env.resolvePlaceholders(s.cron());
                    if (!cron.isEmpty()) {
                        return s.zone().isEmpty() ? cron : cron + " " + env.resolvePlaceholders(s.zone());
                    }
                    Duration d = JobScheduleMetrics.period(s, env);
                    return d == null ? "" : "every " + d;
                })
                .findFirst()
                .orElse("");
    }

    private static String lockAtMost(Method m) {
        SchedulerLock lock = m.getAnnotation(SchedulerLock.class);
        return lock == null ? "" : lock.lockAtMostFor();
    }
}
