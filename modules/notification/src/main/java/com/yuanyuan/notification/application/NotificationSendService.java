package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.domain.ConditionExpr;
import com.yuanyuan.notification.domain.TemplateRenderer;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SendLogRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 发送：查模板（最新 ACTIVE 版本）→ 抑制名单 → 发送日志占位（幂等）→ 合规关口（{@link SendPolicy}）→ 调渠道发送 → 回写状态。
 * 日志只记地址哈希与消息号，不记收件地址与正文（验证码等）。
 *
 * <p>事务边界（review 跟进 C，变更 iteration-4 #190）：调渠道一律不在数据库事务内。
 * <ul>
 *   <li>占位与回写各自一个短的新事务（REQUIRES_NEW）。已提交的发送日志就是“发过 / 正在发”的凭据，
 *       调用方事务回滚、事件重投都不会因为日志随之回滚而重复发信；</li>
 *   <li>调用方处在事务中（如隐私请求受理回执）：登记到该事务提交后再发，回滚则不发（这时返回 PENDING）；</li>
 *   <li>事件驱动的监听器不开事务（NOT_SUPPORTED），经 {@link #sendForEvent} 发送。临时故障（{@link ChannelTemporaryException}）抛出，
 *       占位保持 PENDING，事件保持未完成；事件发布登记补投时，到期的 PENDING（{@link #backoff}：2、4、8、16、32、60、60 分钟）以条件更新
 *       重新占用再发，最多 {@link #MAX_ATTEMPTS} 次（约 3 小时），之后置 FAILED 并计指标。没到期时同样抛出：
 *       正常返回会让事件被标记完成，重试链就断了（变更 iteration-5 #302）。另一方可能正在发时先等它的结果。</li>
 *   <li>同步调用（{@link #sendNow}）：验证码等一次性内容只尝试一次，临时故障记 FAILED 并计指标，调用方拿到结果自行处理；其余（新设备提醒、改邮箱通知、隐私回执、
 *       游客工单回执等）先把地址与变量加密存到 {@link SyncRetryPayloads}，临时故障保持 PENDING，由 {@link SyncSendRetryJob} 按同一套退避重发，到终态即删除（变更 iteration-5 #453）。</li>
 * </ul>
 * 进程在发送途中退出留下的 PENDING 由 {@link SendLogSweepJob} 收尾。
 * 仍可能重复的窗口：渠道已受理、回写 SENT 之前进程退出或回复丢失（邮件渠道没有幂等键，一期接受）。
 *
 * <p>渠道分派（消息渠道 SPI，变更 iteration-4 #222）：按发送日志的渠道选 {@link ChannelDeliverer}。EMAIL / SMS 经 channel-messaging
 * 路由到配置的供应商；没有投递器（INBOX 尚未实现）或没有供应商（一期短信）时抛业务异常，发送日志记 FAILED 与错误码，不静默丢弃。
 * 渠道名不是已知渠道（EMAIL / SMS / INBOX）时直接拒绝（NOTIFY_CHANNEL_NOT_SUPPORTED），不写发送日志。
 */
@Service
class NotificationSendService implements NotificationSendApi {

    private static final Logger log = LoggerFactory.getLogger(NotificationSendService.class);

    /** 首次重试前的等待，同时是占位租约：长于一次渠道调用的超时。之后每次翻倍。 */
    static final Duration CLAIM_LEASE = Duration.ofMinutes(2);
    /** 重试间隔上限。 */
    static final Duration MAX_BACKOFF = Duration.ofHours(1);
    /** 同一封邮件最多发送尝试次数（含首次）：覆盖约 3 小时的渠道故障。 */
    static final int MAX_ATTEMPTS = 8;
    /** 轮询并发发送方结果的间隔。 */
    private static final Duration IN_FLIGHT_POLL = Duration.ofMillis(200);

    static final String PENDING = "PENDING";
    static final String SENT = "SENT";
    static final String FAILED = "FAILED";
    static final String SUPPRESSED = "SUPPRESSED";
    static final String RETRY_EXHAUSTED = "NOTIFY_RETRY_EXHAUSTED";
    static final String RETRY_EXPIRED = "NOTIFY_RETRY_EXPIRED";
    static final String CONDITION_NOT_MET = "NOTIFY_CONDITION_NOT_MET";
    static final String DEFAULT_LOCALE = "en-US";

    /** 站点语言（cn-#57）：按部署固定，中国站 zh-CN、其余 en-US；与 {@link NoticeText} 生成的变量文字同一口径。 */
    static String siteLocale() {
        return com.yuanyuan.common.site.SiteContext.chinaSite() ? "zh-CN" : DEFAULT_LOCALE;
    }
    /** 收件人类型：B2B 采购商联系人（不是用户，id 与买家 id 可能相同）。 */
    static final String B2B_CONTACT = "B2B_CONTACT";

    static final String HEADER_REPLY_TO = "Reply-To";
    /** 回信地址：单个裸邮箱。整串匹配且不允许空白与控制字符，换行、多个地址、显示名都不过。 */
    private static final Pattern BARE_EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+\\-]{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}");

    private static final int MAX_EMAIL = 254;

    /** 发送路径。 */
    enum Mode {
        /** 只试一次，临时故障记 FAILED（验证码等）。 */
        ONCE,
        /** 有重发载荷：临时故障保持 PENDING，由任务重发。 */
        DURABLE,
        /** 事件监听器：没有结果时抛出，事件保持未完成。 */
        EVENT
    }

    private final NotificationTemplateMapper templates;
    private final SendLogMapper sendLogs;
    private final SuppressionMapper suppression;
    private final SendPolicy policy;
    private final EventTemplateMappingMapper eventMappings;
    private final Map<MessageChannel, ChannelDeliverer> deliverers = new EnumMap<>(MessageChannel.class);
    private final Clock clock;
    private final TransactionTemplate txNew;
    private final NotificationSendMetrics metrics;
    private final SyncRetryPayloads payloads;
    private ObjectProvider<RecipientResolver> recipients;
    /** 一次渠道调用的上限（SMTP 连接 3 秒 + 读写各 5 秒，留余量）；测试可调小。 */
    Duration inFlightWait = Duration.ofSeconds(15);

    NotificationSendService(
            NotificationTemplateMapper templates,
            SendLogMapper sendLogs,
            SuppressionMapper suppression,
            SendPolicy policy,
            EventTemplateMappingMapper eventMappings,
            List<ChannelDeliverer> deliverers,
            Clock clock,
            PlatformTransactionManager tm,
            NotificationSendMetrics metrics,
            SyncRetryPayloads payloads) {
        this.payloads = payloads;
        this.templates = templates;
        this.sendLogs = sendLogs;
        this.suppression = suppression;
        this.policy = policy;
        this.eventMappings = eventMappings;
        for (ChannelDeliverer d : deliverers) {
            for (MessageChannel c : d.channels()) {
                if (this.deliverers.putIfAbsent(c, d) != null) {
                    throw new IllegalStateException("duplicate notification deliverer for channel " + c);
                }
            }
        }
        this.clock = clock;
        this.txNew = new TransactionTemplate(tm);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.metrics = metrics;
    }

    /** 按收件人语言选模板时用（用户模块实现，运行时取，避免启动期循环依赖；单元测试可不设）。 */
    @Autowired(required = false)
    void setRecipients(ObjectProvider<RecipientResolver> recipients) {
        this.recipients = recipients;
    }

    @Override
    public boolean emailMappingEnabled(String eventType, String recipientRole, String templateCode) {
        return eventMappings.templates(eventType, recipientRole).contains(templateCode);
    }

    @Override
    public SendResult sendNow(SendNowCommand cmd) {
        return sendNow(cmd, SendOptions.NONE);
    }

    @Override
    public SendResult sendNow(SendNowCommand cmd, SendOptions opts) {
        channelOf(cmd.channel());
        SendOptions options = checked(opts);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            SendLogRow existing = findExisting(cmd);
            if (existing != null && !PENDING.equals(existing.status)) {
                return new SendResult(existing.messageNo, existing.status);
            }
            // 载荷随调用方事务提交：回滚则没有；提交后进程退出，任务还能发出去
            boolean durable = payloads.eligible(cmd) && payloads.save(cmd, options);
            deferUntilCommitted(cmd, options, durable);
            return new SendResult(existing == null ? null : existing.messageNo, PENDING);
        }
        if (!payloads.eligible(cmd)) {
            return deliver(cmd, options, Mode.ONCE);
        }
        SendLogRow existing = findExisting(cmd);
        if (existing != null && !PENDING.equals(existing.status)) {
            return new SendResult(existing.messageNo, existing.status);
        }
        return payloads.save(cmd, options) ? deliverDurable(cmd, options) : deliver(cmd, options, Mode.ONCE);
    }

    /** 带重发载荷的发送：到终态删除载荷，否则留给 {@link SyncSendRetryJob}。 */
    SendResult deliverDurable(SendNowCommand cmd) {
        return deliverDurable(cmd, SendOptions.NONE);
    }

    SendResult deliverDurable(SendNowCommand cmd, SendOptions options) {
        SendResult r;
        try {
            r = deliver(cmd, options, Mode.DURABLE);
        } catch (BizException e) {
            // 模板不存在之类，重发也不会好；数据库等其他异常留着载荷，由任务再试
            payloads.clear(cmd);
            throw e;
        }
        if (!PENDING.equals(r.status())) {
            payloads.clear(cmd);
        }
        return r;
    }

    /** 载荷过期仍未发出：发送日志收尾并计指标（告警 shop-notification-send-failed）。 */
    void giveUpExpired(SyncRetryPayloads.Stored s) {
        LocalDateTime now = now();
        Integer n = txNew.execute(st -> sendLogs.update(
                null,
                new UpdateWrapper<SendLogRow>()
                        .set("status", FAILED)
                        .set("error_code", RETRY_EXPIRED)
                        .set("updated_at", now)
                        .eq("event_id", s.eventId())
                        .eq("template_code", s.templateCode())
                        .eq("channel", s.channel())
                        .eq("recipient_type", s.recipientType())
                        .eq("recipient_id", s.recipientId())
                        .eq("status", PENDING)));
        if (n != null && n > 0) {
            metrics.failed(NotificationSendMetrics.RETRY_EXHAUSTED);
        }
    }

    @Override
    public SendResult sendForEvent(SendNowCommand cmd) {
        return sendForEvent(cmd, SendOptions.NONE);
    }

    @Override
    public SendResult sendForEvent(SendNowCommand cmd, SendOptions opts) {
        channelOf(cmd.channel());
        SendOptions options = checked(opts);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            // 事件监听器都不开事务（NOT_SUPPORTED）；万一在事务里，提交后才能发，这次的结果带不回事件发布登记
            return sendNow(cmd, options);
        }
        if (!conditionAllows(cmd)) {
            return suppressByCondition(cmd, options);
        }
        return deliver(cmd, options, Mode.EVENT);
    }

    /**
     * 映射条件（变更 iteration-5 #528）：模板有多条启用映射时任一通过即发；没有映射（代码直接发的）不过滤。
     * 只看发送变量，不执行任何代码。库里的表达式解析失败（保存时已校验，只可能是手改库）按通过处理：多发一封好过漏发，告警提醒。
     */
    private boolean conditionAllows(SendNowCommand cmd) {
        List<String> conditions = eventMappings.conditions(cmd.templateCode());
        if (conditions == null || conditions.isEmpty()) {
            return true;
        }
        for (String expr : conditions) {
            if (ConditionExpr.isBlank(expr)) {
                return true;
            }
            try {
                if (ConditionExpr.parse(expr).test(cmd.variables())) {
                    return true;
                }
            } catch (ConditionExpr.InvalidConditionException e) {
                log.error("invalid notification condition, sending anyway: template={}", cmd.templateCode());
                metrics.failed(NotificationSendMetrics.INVALID_CONDITION);
                return true;
            }
        }
        return false;
    }

    /** 条件不满足：留一行 SUPPRESSED，客诉时查得到“为什么没收到”；幂等键相同，重投不再判定。 */
    private SendResult suppressByCondition(SendNowCommand cmd, SendOptions options) {
        SendLogRow existing = findExisting(cmd);
        if (existing != null) {
            return new SendResult(existing.messageNo, existing.status);
        }
        SendLogRow row = newRow(cmd, options);
        row.status = SUPPRESSED;
        row.errorCode = CONDITION_NOT_MET;
        if (!insertClaim(row)) {
            SendLogRow first = findExisting(cmd);
            return first == null
                    ? new SendResult(row.messageNo, SUPPRESSED)
                    : new SendResult(first.messageNo, first.status);
        }
        return new SendResult(row.messageNo, SUPPRESSED);
    }

    /**
     * 登记到调用方事务提交后发送。afterCommit 阶段之内再登记的同步回调收不到 afterCommit（Spring 只遍历快照），
     * 但仍会收到 afterCompletion，所以两处都接、只执行一次。回调里发送失败只记日志（调用方事务已提交，不能再回滚）。
     */
    private void deferUntilCommitted(SendNowCommand cmd, SendOptions options, boolean durable) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private boolean done;

            @Override
            public void afterCommit() {
                run();
            }

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    run();
                }
            }

            private void run() {
                if (done) {
                    return;
                }
                done = true;
                try {
                    if (durable) {
                        deliverDurable(cmd, options);
                    } else {
                        deliver(cmd, options, Mode.ONCE);
                    }
                } catch (RuntimeException e) {
                    log.warn(
                            "deferred notification send failed: template={}, cause={}",
                            cmd.templateCode(),
                            e.getClass().getSimpleName());
                }
            }
        });
    }

    /**
     * 不在调用方事务内执行：占位 → 渠道 → 回写，占位与回写各一个短事务。
     *
     * @param mode 临时故障时怎么办，见 {@link Mode}
     */
    SendResult deliver(SendNowCommand cmd, Mode mode) {
        return deliver(cmd, SendOptions.NONE, mode);
    }

    /**
     * 发送一条通知（发送记录先占位，同一请求只发一次）：已有终态记录的直接返回；处理中的记录到了重试时间才重新占用，否则事件模式等在途结果、
     * 其余返回当前状态。占位后按合规关口判定（退订等被拦的记对应终态），渲染模板（需要时追加退订页脚）后经渠道发送。
     *
     * 渠道明确拒绝记 FAILED 不再重试；临时失败时事件模式抛出（由补投重发），持久模式按退避延后重发，一次性内容（验证码）记 FAILED。
     * 其他异常向上抛出，占位保持处理中，由补投或 SendLogSweepJob 收尾。
     */
    SendResult deliver(SendNowCommand cmd, SendOptions options, Mode mode) {
        Claim claim = claim(cmd, options, mode);
        if (claim.result() != null) {
            return claim.result();
        }
        SendLogRow row = claim.row();
        NotificationTemplateRow tpl =
                template(cmd.templateCode(), cmd.channel(), row.templateLocale, row.templateVersion);
        MessageChannel channel = channelOf(cmd.channel());
        // 合规关口（变更 iteration-5 #153）：占位之后判定，重投时也重新判定——买家在两次尝试之间退订，不再发
        SendPolicy.Verdict verdict = policy.evaluate(cmd, channel, tpl.category, row.addressHash);
        if (verdict.blocked()) {
            finish(row, verdict.blockedStatus(), "", "", verdict.blockedCode());
            return new SendResult(row.messageNo, row.status);
        }
        String subject = TemplateRenderer.render(tpl.subject, cmd.variables());
        String body = TemplateRenderer.render(tpl.body, cmd.variables());
        if (verdict.footer() != null) {
            body = body + "\n\n" + verdict.footer();
        }
        return dispatch(cmd, options, mode, row, tpl, channel, verdict, subject, body);
    }

    /** 占位结果：result 非空表示不必发送、直接返回它；否则 row 是本次占到的发送记录。 */
    private record Claim(SendLogRow row, SendResult result) {
        static Claim done(SendResult result) {
            return new Claim(null, result);
        }
    }

    /**
     * 占位：已有终态记录的直接返回；处理中的到了重试时间才重新占用，否则事件模式等在途结果、其余返回当前状态；
     * 没有记录时插入占位，并发的同一请求返回对方的结果。
     */
    private Claim claim(SendNowCommand cmd, SendOptions options, Mode mode) {
        SendLogRow row = findExisting(cmd);
        if (row != null) {
            if (!PENDING.equals(row.status)) {
                return Claim.done(new SendResult(row.messageNo, row.status));
            }
            int maxAttempts = mode == Mode.DURABLE ? payloads.maxAttempts(cmd.templateCode()) : MAX_ATTEMPTS;
            if (!reclaim(row, maxAttempts)) {
                // 还没到下一次尝试时间、另一方正在发送；或次数已用尽（此时 row 已是 FAILED）
                if (mode == Mode.EVENT && PENDING.equals(row.status)) {
                    return Claim.done(awaitInFlight(cmd, row));
                }
                return Claim.done(new SendResult(row.messageNo, row.status));
            }
        } else {
            row = newRow(cmd, options);
            if (!insertClaim(row)) {
                // 并发的同一请求：另一方已占位（读不到时按处理中返回，不重复发送）
                SendLogRow first = findExisting(cmd);
                return Claim.done(
                        first == null
                                ? new SendResult(row.messageNo, PENDING)
                                : new SendResult(first.messageNo, first.status));
            }
            if (SUPPRESSED.equals(row.status)) {
                return Claim.done(new SendResult(row.messageNo, row.status));
            }
        }
        return new Claim(row, null);
    }

    /** 经渠道发送并回写结果：渠道明确拒绝记 FAILED；临时失败按模式抛出、延后重发或记 FAILED。 */
    private SendResult dispatch(
            SendNowCommand cmd,
            SendOptions options,
            Mode mode,
            SendLogRow row,
            NotificationTemplateRow tpl,
            MessageChannel channel,
            SendPolicy.Verdict verdict,
            String subject,
            String body) {
        try {
            SendReceipt r = deliverTo(cmd, options, row, tpl, channel, verdict, subject, body);
            finish(row, SENT, r.provider(), r.providerMessageId(), "");
        } catch (BizException e) {
            // 渠道明确拒绝（地址无效、未配置等）：终态 FAILED，不再重试
            log.warn(
                    "notification send failed: messageNo={}, template={}, channel={}, code={}",
                    row.messageNo,
                    row.templateCode,
                    channel,
                    e.code());
            finish(row, FAILED, "", "", e.code());
        } catch (ChannelTemporaryException e) {
            log.warn(
                    "notification send temporarily failed: messageNo={}, template={}, channel={}, attempt={}, cause={}",
                    row.messageNo,
                    row.templateCode,
                    channel,
                    (row.retryCount == null ? 0 : row.retryCount) + 1,
                    e.getMessage());
            if (mode == Mode.EVENT) {
                // 占位保持 PENDING，事件保持未完成，到期后由补投重新占用
                throw e;
            }
            if (mode == Mode.DURABLE) {
                // 占位保持 PENDING，到期后由任务按载荷重发
                payloads.delay(cmd, backoff(row.retryCount == null ? 0 : row.retryCount));
                return new SendResult(row.messageNo, row.status);
            }
            // 一次性内容（验证码）不重投：记终态，调用方按结果处理
            finish(row, FAILED, "", "", e.code());
            metrics.failed(NotificationSendMetrics.SYNC_TEMPORARY);
        }
        // 其他异常（数据库等）向上抛出：占位保持 PENDING，事件路径由补投重新占用，其余由 SendLogSweepJob 收尾
        return new SendResult(row.messageNo, row.status);
    }

    /** 按渠道取发送器并发送（没有发送器报 NOTIFY_CHANNEL_NOT_SUPPORTED）。 */
    private SendReceipt deliverTo(
            SendNowCommand cmd,
            SendOptions options,
            SendLogRow row,
            NotificationTemplateRow tpl,
            MessageChannel channel,
            SendPolicy.Verdict verdict,
            String subject,
            String body) {
        ChannelDeliverer deliverer = deliverers.get(channel);
        if (deliverer == null) {
            throw new BizException(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED);
        }
        return deliverer.deliver(new ChannelDeliverer.Delivery(
                channel,
                row.messageNo,
                cmd.recipientType(),
                cmd.recipientId(),
                cmd.address(),
                subject,
                body,
                tpl.category,
                cmd.variables() == null ? null : cmd.variables().get("link"),
                headers(channel, verdict.headers(), options),
                options.bizIdentity(),
                row.templateCode,
                cmd.variables()));
    }

    /**
     * 事件路径遇到 PENDING：刚占位的可能正被并发的另一方发送（同一请求号的两个事件，如 OrderPaid 与 PaySucceeded 收齐时都会触发订单确认），
     * 等它出结果，不必让这个事件多等一轮补投（至少 5 分钟）。监听器不开事务、不占连接，跑在虚拟线程上，等待的代价很小。
     * 超过上次尝试时间 {@link #inFlightWait} 的不可能还在发（渠道超时更短），是在等退避，直接让事件保持未完成。
     */
    private SendResult awaitInFlight(SendNowCommand cmd, SendLogRow row) {
        if (row.updatedAt != null && row.updatedAt.isAfter(now().minus(inFlightWait))) {
            long deadline = System.nanoTime() + inFlightWait.toNanos();
            while (System.nanoTime() < deadline) {
                try {
                    Thread.sleep(IN_FLIGHT_POLL);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                // 新事务读：监听器 NOT_SUPPORTED 时事务同步仍开启，整个方法共用一个 SqlSession，直接读只会拿到一级缓存里的 PENDING，
                // 对方发完了也看不到，15 秒后抛出，事件要等下一轮补投（变更 iteration-5 #348）
                SendLogRow current = txNew.execute(s -> findExisting(cmd));
                if (current != null && !PENDING.equals(current.status)) {
                    return new SendResult(current.messageNo, current.status);
                }
            }
        }
        throw new NotificationRetryLaterException(row.messageNo);
    }

    private SendLogRow newRow(SendNowCommand cmd, SendOptions options) {
        String locale = localeFor(cmd, options);
        NotificationTemplateRow tpl = template(cmd.templateCode(), cmd.channel(), locale, null);
        MessageChannel ch = channelOf(cmd.channel());
        // 站内信没有地址：按收件人身份（类型:id）取哈希（变更 iteration-4 #311）
        String addressHash = addressHash(
                ch,
                ch == MessageChannel.INBOX
                                && (cmd.address() == null || cmd.address().isBlank())
                        ? cmd.recipientType() + ":" + cmd.recipientId()
                        : cmd.address());
        LocalDateTime now = now();
        SendLogRow row = new SendLogRow();
        row.messageNo = newMessageNo();
        row.eventId = cmd.requestId();
        row.templateCode = cmd.templateCode();
        row.templateVersion = tpl.version;
        row.templateLocale = locale;
        row.channel = cmd.channel();
        row.recipientType = cmd.recipientType();
        row.recipientId = cmd.recipientId();
        row.addressHash = addressHash;
        row.status = suppression.countAllScope(cmd.channel(), addressHash) > 0 ? SUPPRESSED : PENDING;
        row.provider = "";
        row.providerMsgId = "";
        row.errorCode = "";
        row.retryCount = 0;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    /** 占位（新事务立即提交）；唯一键冲突返回 false。 */
    private boolean insertClaim(SendLogRow row) {
        try {
            txNew.executeWithoutResult(st -> sendLogs.insert(row));
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** 第 attempts 次重试前的等待：2 分钟起每次翻倍，封顶 1 小时。 */
    static Duration backoff(int attempts) {
        int shift = Math.min(Math.max(attempts, 0), 10);
        Duration d = CLAIM_LEASE.multipliedBy(1L << shift);
        return d.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : d;
    }

    /**
     * 重新占用到期的 PENDING（上次发送中途异常或进程退出）：以读到的 retry_count 与 updated_at 为条件更新，
     * 并发的重投只有一方成功。次数用尽置 FAILED。
     */
    private boolean reclaim(SendLogRow row, int maxAttempts) {
        LocalDateTime now = now();
        int attempts = row.retryCount == null ? 0 : row.retryCount;
        if (row.updatedAt != null && row.updatedAt.isAfter(now.minus(backoff(attempts)))) {
            return false;
        }
        if (attempts + 1 >= maxAttempts) {
            log.error(
                    "notification send gave up after {} attempts: messageNo={}, template={}",
                    attempts + 1,
                    row.messageNo,
                    row.templateCode);
            finish(row, FAILED, "", "", RETRY_EXHAUSTED);
            metrics.failed(NotificationSendMetrics.RETRY_EXHAUSTED);
            return false;
        }
        Integer n = txNew.execute(st -> sendLogs.update(
                null,
                new UpdateWrapper<SendLogRow>()
                        .set("retry_count", attempts + 1)
                        .set("updated_at", now)
                        .eq("id", row.id)
                        .eq("status", PENDING)
                        .eq("retry_count", attempts)
                        .eq("updated_at", row.updatedAt)));
        if (n == null || n == 0) {
            return false;
        }
        row.retryCount = attempts + 1;
        row.updatedAt = now;
        return true;
    }

    /** 回写结果（只从 PENDING 迁出）。 */
    private void finish(SendLogRow row, String status, String provider, String providerMsgId, String errorCode) {
        LocalDateTime now = now();
        txNew.executeWithoutResult(st -> sendLogs.update(
                null,
                new UpdateWrapper<SendLogRow>()
                        .set("status", status)
                        .set("provider", provider)
                        .set("provider_msg_id", providerMsgId)
                        .set("error_code", errorCode)
                        .set("updated_at", now)
                        .eq("id", row.id)
                        .eq("status", PENDING)));
        row.status = status;
        row.provider = provider;
        row.providerMsgId = providerMsgId;
        row.errorCode = errorCode;
        row.updatedAt = now;
    }

    /**
     * 选语言（变更 iteration-5 #529；站点语言 cn-#57）：调用方指定了语言就直接用它（没有 ACTIVE 版本用 en-US），不查收件人；
     * 否则依次取收件人语言、站点语言（{@link #siteLocale()}），哪个有 ACTIVE 版本用哪个，都没有回退 en-US。
     * 只有这个模板发布过其他语言才查收件人；B2B_CONTACT 的 id 不是用户 id，任何时候都不拿去解析（b2b-#20）。
     * 中国站只有手机号的买家解析不到收件人，按站点语言选中文模板。
     */
    private String localeFor(SendNowCommand cmd, SendOptions options) {
        List<NotificationTemplateRow> active = templates.selectList(new QueryWrapper<NotificationTemplateRow>()
                .select("locale")
                .eq("template_code", cmd.templateCode())
                .eq("channel", cmd.channel())
                .eq("status", "ACTIVE"));
        Set<String> locales = active == null
                ? Set.of()
                : active.stream().map(r -> r.locale).filter(Objects::nonNull).collect(Collectors.toSet());
        boolean resolvable = recipients != null && !B2B_CONTACT.equals(cmd.recipientType());
        return pickLocale(locales, options.locale(), siteLocale(), () -> {
            if (!resolvable) {
                return null;
            }
            RecipientResolver resolver = recipients.getIfAvailable();
            return resolver == null
                    ? null
                    : resolver.resolve(cmd.recipientId())
                            .map(RecipientResolver.Recipient::locale)
                            .orElse(null);
        });
    }

    /**
     * 选语言的纯判定（便于单测）：指定了语言按它（没有 ACTIVE 用 en-US）；模板只有 en-US 直接 en-US、不查收件人；
     * 否则收件人语言 → 站点语言 → en-US，取第一个有 ACTIVE 版本的。
     */
    static String pickLocale(
            Set<String> locales, String requested, String site, java.util.function.Supplier<String> recipientLocale) {
        if (requested != null) {
            return locales.contains(requested) ? requested : DEFAULT_LOCALE;
        }
        if (locales.isEmpty() || locales.equals(Set.of(DEFAULT_LOCALE))) {
            return DEFAULT_LOCALE;
        }
        String wanted = recipientLocale.get();
        if (wanted != null && locales.contains(wanted)) {
            return wanted;
        }
        return site != null && locales.contains(site) ? site : DEFAULT_LOCALE;
    }

    /** 模板：version 为空取该语言最新 ACTIVE 版本，否则取占位时记录的版本（重发与首发内容一致）。 */
    private NotificationTemplateRow template(String code, String channel, String locale, Integer version) {
        QueryWrapper<NotificationTemplateRow> q = new QueryWrapper<NotificationTemplateRow>()
                .eq("template_code", code)
                .eq("channel", channel)
                .eq("locale", locale == null ? DEFAULT_LOCALE : locale);
        if (version == null) {
            q.eq("status", "ACTIVE");
        } else {
            q.eq("version", version);
        }
        return templates.selectList(q.orderByDesc("version").last("LIMIT 1")).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(NotificationError.NOTIFY_TEMPLATE_NOT_FOUND));
    }

    /** 发送选项在写发送日志之前校验：不合法的回信地址直接拒绝（不发出没法回信、或被注入邮件头的信）。 */
    private static SendOptions checked(SendOptions options) {
        if (options == null) {
            return SendOptions.NONE;
        }
        String replyTo = options.replyTo();
        if (replyTo != null
                && (replyTo.length() > MAX_EMAIL || !BARE_EMAIL.matcher(replyTo).matches())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return options;
    }

    /** 邮件附加头：合规关口给的（退订）加上回信地址。 */
    private static Map<String, String> headers(
            MessageChannel channel, Map<String, String> policyHeaders, SendOptions options) {
        if (channel != MessageChannel.EMAIL || options.replyTo() == null) {
            return policyHeaders;
        }
        Map<String, String> all = new LinkedHashMap<>(policyHeaders);
        all.put(HEADER_REPLY_TO, options.replyTo());
        return all;
    }

    /** 渠道名 → 枚举；不是已知渠道直接拒绝（调用方参数错误）。 */
    static MessageChannel channelOf(String channel) {
        if (channel != null) {
            for (MessageChannel c : MessageChannel.values()) {
                if (c.name().equals(channel)) {
                    return c;
                }
            }
        }
        throw new BizException(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED);
    }

    /**
     * 地址哈希（发送日志与抑制名单共用）：邮箱小写去空白（与用户模块的邮箱哈希一致）；手机号去空白（调用方给 E.164）；
     * 站内信没有地址，按收件人身份由调用方传入的标识取哈希。
     */
    static String addressHash(MessageChannel channel, String address) {
        String a = address == null ? "" : address;
        return channel == MessageChannel.EMAIL ? Hashes.emailHash(a) : Hashes.sha256Hex(a.trim());
    }

    /** 消息号：M + 15 位十六进制随机数（长度固定）。 */
    static String newMessageNo() {
        return "M" + Hashes.sha256Hex(Hashes.randomToken()).substring(0, 15).toUpperCase(Locale.ROOT);
    }

    private SendLogRow findExisting(SendNowCommand cmd) {
        return sendLogs.selectOne(new QueryWrapper<SendLogRow>()
                .eq("event_id", cmd.requestId())
                .eq("template_code", cmd.templateCode())
                .eq("channel", cmd.channel())
                .eq("recipient_type", cmd.recipientType())
                .eq("recipient_id", cmd.recipientId()));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
