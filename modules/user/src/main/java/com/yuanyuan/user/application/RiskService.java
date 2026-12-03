package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.open.api.HumanVerificationApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.domain.ChargebackRiskRules;
import com.yuanyuan.user.domain.RiskSignalRules;
import com.yuanyuan.user.domain.RiskValues;
import com.yuanyuan.user.domain.VelocityRules;
import com.yuanyuan.user.domain.VelocityRules.Rule;
import com.yuanyuan.user.infrastructure.RiskCounters;
import com.yuanyuan.user.infrastructure.RiskDecisionMapper;
import com.yuanyuan.user.infrastructure.RiskDecisionRow;
import com.yuanyuan.user.infrastructure.UserAddressMapper;
import com.yuanyuan.user.infrastructure.UserAddressRow;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 风控判定（迭代 2 最小版：黑名单 + 频率规则，设计变更 iteration-2 #28、#70–#74）。
 *
 * <ul>
 *   <li>黑名单命中 → BLOCK（原因码 BLOCKLIST_{类型}）；否则按场景的频率规则在 Redis 计数，超阈值 → CHALLENGE / BLOCK（VELOCITY_{维度}）</li>
 *   <li>requestId 幂等：已有判定直接返回，不重复计数</li>
 *   <li>求值（查黑名单、读阈值、Redis 计数）在虚拟线程中执行并限时（risk_config assess.timeout-ms，默认 150ms）；
 *       超时或故障按 ALLOW 降级，原因码 RISK_DEGRADED，WARN 日志 + 计数器 risk.assess.degraded 告警</li>
 *   <li>判定记录用独立事务写入（调用方事务回滚时记录仍保留）；写入失败只告警，不影响结论</li>
 * </ul>
 */
@Service
class RiskService implements RiskApi, DisposableBean {

    static final String DEGRADED = "RISK_DEGRADED";
    /** 计数占位键前缀与过期时间：同一 requestId 只计一次频率（判定记录写入后由 findPrevious 拦截，占位只需覆盖并发窗口）。 */
    static final String REQUEST_CLAIM_PREFIX = "risk:req:";

    static final Duration REQUEST_CLAIM_TTL = Duration.ofMinutes(10);
    /** 账号有拒付 / 早期欺诈预警历史（风险分来自 {@link ChargebackRiskRules}）。 */
    static final String CHARGEBACK_HISTORY = "CHARGEBACK_HISTORY";

    private static final Logger log = LoggerFactory.getLogger(RiskService.class);
    private static final TypeReference<List<String>> LIST = new TypeReference<>() {};

    private final RiskConfigStore config;
    private final RefundRiskService refundRisks;
    private final ChargebackRiskService chargebacks;
    private final RiskBlocklist blocklist;
    private final RiskCounters counters;
    private final RiskDecisionMapper decisions;
    private final UserAddressMapper addresses;
    private final JdbcClient jdbc;
    private final TransactionTemplate newTx;
    private final IdGenerator ids;
    private final SecurityKeys keys;
    private final JsonMapper json;
    private final Clock clock;
    private final ObjectProvider<MeterRegistry> meters;
    private final HumanVerificationApi human;
    private final RiskSignals signals;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    RiskService(
            RiskConfigStore config,
            RiskBlocklist blocklist,
            RiskCounters counters,
            RiskDecisionMapper decisions,
            UserAddressMapper addresses,
            JdbcClient jdbc,
            PlatformTransactionManager txManager,
            IdGenerator ids,
            SecurityKeys keys,
            JsonMapper json,
            Clock clock,
            ObjectProvider<MeterRegistry> meters,
            RefundRiskService refundRisks,
            ChargebackRiskService chargebacks,
            HumanVerificationApi human,
            RiskSignals signals) {
        this.human = human;
        this.signals = signals;
        this.refundRisks = refundRisks;
        this.chargebacks = chargebacks;
        this.config = config;
        this.blocklist = blocklist;
        this.counters = counters;
        this.decisions = decisions;
        this.addresses = addresses;
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.ids = ids;
        this.keys = keys;
        this.json = json;
        this.clock = clock;
        this.meters = meters;
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    // ---------- assess ----------

    @Override
    public RiskAssessment assess(RiskAssessRequest req) {
        if (req == null
                || req.scene() == null
                || req.requestId() == null
                || req.requestId().isBlank()
                || req.requestId().length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.riskRequired"));
        }
        RiskAssessment previous = findPrevious(req.requestId());
        if (previous != null) {
            return withProvider(previous);
        }
        RiskAssessment result;
        Duration timeout = config.timeout();
        CompletableFuture<RiskAssessment> f = CompletableFuture.supplyAsync(() -> evaluate(req), executor);
        try {
            result = f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            result = degraded(req, "timeout");
        } catch (ExecutionException e) {
            result = degraded(
                    req,
                    e.getCause() == null ? "error" : e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = degraded(req, "interrupted");
        }
        return withProvider(persist(req, result));
    }

    /**
     * 人机验证启用时（Turnstile，一期收尾 A6，变更 iteration-4 #300）CHALLENGE 带上 challengeProvider，调用方据此让前端完成挑战后
     * 带令牌重试（verifyChallenge）；关闭时保持 null，仍按“稍后再试”处置（iteration-2 #72）。
     */
    private RiskAssessment withProvider(RiskAssessment a) {
        String provider = human.provider();
        if (a.verdict() != RiskVerdict.CHALLENGE || provider == null || provider.equals(a.challengeProvider())) {
            return a;
        }
        return new RiskAssessment(a.verdict(), a.reasonCodes(), a.score(), provider, a.retryAfterSeconds());
    }

    private RiskAssessment findPrevious(String requestId) {
        try {
            RiskDecisionRow row = decisions.selectOne(new QueryWrapper<RiskDecisionRow>().eq("request_id", requestId));
            return row == null ? null : view(row);
        } catch (RuntimeException e) {
            // 库不可用：继续判定，写入时再按幂等键去重
            return null;
        }
    }

    private RiskAssessment degraded(RiskAssessRequest req, String cause) {
        log.warn("risk assess degraded to ALLOW: scene={} cause={}", req.scene(), cause);
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter("risk.assess.degraded", "scene", req.scene().name())
                    .increment();
        }
        return new RiskAssessment(RiskVerdict.ALLOW, List.of(DEGRADED), 0, null);
    }

    /** 求值：先查黑名单，未命中再计频。在虚拟线程中执行。 */
    RiskAssessment evaluate(RiskAssessRequest req) {
        Map<BlockType, String> values = identityValues(req);
        Set<String> reasons = new LinkedHashSet<>();
        for (BlockType hit : blocklist.hits(values)) {
            reasons.add("BLOCKLIST_" + hit.name());
        }
        if (!reasons.isEmpty()) {
            return new RiskAssessment(RiskVerdict.BLOCK, List.copyOf(reasons), score(RiskVerdict.BLOCK), null);
        }
        List<Rule> rules = new ArrayList<>();
        List<String> counterKeys = new ArrayList<>();
        List<Duration> ttls = new ArrayList<>();
        long now = clock.millis();
        for (Rule rule : config.rules(req.scene())) {
            String hash = velocityHash(rule.dim(), values, req);
            if (hash == null) {
                continue;
            }
            rules.add(rule);
            counterKeys.add("risk:v:" + req.scene().name() + ":" + rule.dim() + ":" + hash.substring(0, 32) + ":"
                    + rule.window() + ":" + VelocityRules.bucket(rule, now));
            ttls.add(rule.duration().plusSeconds(60));
        }
        // 同一 requestId 只计一次（变更 iteration-4 #197）：assess 先查判定记录再求值，并发的同一请求都会走到这里；
        // 计数前 SET NX 占位，没占到的只读当前计数（已含占到者的那一次）求判定，INSERT IGNORE 落库时以先写入的为准
        List<Long> counts = rules.isEmpty()
                ? List.of()
                : counters.incrementOnce(REQUEST_CLAIM_PREFIX + req.requestId(), REQUEST_CLAIM_TTL, counterKeys, ttls)
                        .counts();
        RiskVerdict verdict = RiskVerdict.ALLOW;
        Integer retryAfter = null;
        for (int i = 0; i < rules.size(); i++) {
            RiskVerdict v = VelocityRules.verdict(rules.get(i), counts.get(i));
            if (v != null) {
                verdict = VelocityRules.max(verdict, v);
                reasons.add("VELOCITY_" + rules.get(i).dim());
                // 要等到最晚结束的那个触发窗口过去才不再超限（UAT E22，变更 iteration-5 #754）
                int left = VelocityRules.secondsLeft(rules.get(i), now);
                retryAfter = retryAfter == null ? left : Math.max(retryAfter, left);
            }
        }
        int score = score(verdict);
        Long buyer = buyerId(req);
        // 上线加固信号（一期收尾 A7，变更 iteration-4 #320–#322）
        Signals sig = signals(req, buyer);
        reasons.addAll(sig.reasons());
        if (human.provider() != null) {
            // 只有启用人机验证时信号才升级为 CHALLENGE（买家能通过挑战继续）；关闭时 CHALLENGE 等于“稍后再试”的拒绝，
            // 新账号下单、一次性邮箱发码会被误伤，因此只记原因码与分数（变更 iteration-4 #324）
            verdict = VelocityRules.max(verdict, sig.verdict());
            score = Math.max(score(verdict), score) + sig.extraScore();
        } else {
            score = score + sig.extraScore();
        }
        if (req.scene() == RiskScene.CONFIRM_PAYMENT && buyer != null) {
            // 拒付 / 早期欺诈预警历史提高付款风险分（参考 Stripe Radar；变更 iteration-4 #133）
            ChargebackRiskRules.Result cb = chargebacks.assess(buyer);
            if (cb.score() > 0) {
                reasons.add(CHARGEBACK_HISTORY);
                verdict = VelocityRules.max(verdict, RiskVerdict.valueOf(cb.verdict()));
                score = Math.max(score(verdict), cb.score());
            }
        }
        return new RiskAssessment(verdict, List.copyOf(reasons), score, null, retryAfter);
    }

    record Signals(List<String> reasons, RiskVerdict verdict, int extraScore) {}

    /**
     * 信号：一次性邮箱（发码 / 注册的游客 → CHALLENGE）；注册时长（下单 / 付款 / 领券 / 兑换码时新账号加分，下单且库存紧张时 CHALLENGE）；
     * 近 24 小时未付关单（下单）与付款失败（下单 / 付款确认）达到阈值 → CHALLENGE。阈值 sys_config risk.signal.*。
     */
    Signals signals(RiskAssessRequest req, Long buyer) {
        List<String> reasons = new ArrayList<>();
        RiskVerdict v = RiskVerdict.ALLOW;
        int extra = 0;
        RiskScene scene = req.scene();
        if ((scene == RiskScene.SEND_OTP || scene == RiskScene.SIGN_UP)
                && buyer == null
                && signals.disposable(req.email())) {
            reasons.add(RiskSignalRules.DISPOSABLE_EMAIL);
            v = RiskVerdict.CHALLENGE;
        }
        if (buyer != null
                && (scene == RiskScene.SUBMIT_ORDER
                        || scene == RiskScene.CONFIRM_PAYMENT
                        || scene == RiskScene.CLAIM_COUPON
                        || scene == RiskScene.REDEEM_CODE)) {
            java.time.Instant created = jdbc.sql("SELECT created_at FROM `user` WHERE id = :id")
                    .param("id", buyer)
                    .query(LocalDateTime.class)
                    .optional()
                    .map(t -> t.toInstant(ZoneOffset.UTC))
                    .orElse(null);
            Duration threshold = Duration.ofHours(signals.threshold("risk.signal.new-account-hours", 24));
            if (RiskSignalRules.newAccount(created, clock.instant(), threshold)) {
                reasons.add(RiskSignalRules.NEW_ACCOUNT);
                extra += RiskSignalRules.NEW_ACCOUNT_SCORE;
                Map<String, String> attrs = req.attributes() == null ? Map.of() : req.attributes();
                if (scene == RiskScene.SUBMIT_ORDER && "true".equals(attrs.get(ATTR_LOW_STOCK))) {
                    v = VelocityRules.max(v, RiskVerdict.CHALLENGE);
                }
            }
        }
        if (buyer != null && scene == RiskScene.SUBMIT_ORDER) {
            long closes = signals.last24h(RiskSignals.KIND_UNPAID_CLOSE, buyer);
            if (RiskSignalRules.reached(closes, signals.threshold("risk.signal.unpaid-closes-24h", 5))) {
                reasons.add(RiskSignalRules.UNPAID_CLOSES);
                v = VelocityRules.max(v, RiskVerdict.CHALLENGE);
            }
        }
        if (buyer != null && (scene == RiskScene.SUBMIT_ORDER || scene == RiskScene.CONFIRM_PAYMENT)) {
            long fails = signals.last24h(RiskSignals.KIND_PAY_FAIL, buyer);
            if (RiskSignalRules.reached(fails, signals.threshold("risk.signal.pay-failures-24h", 5))) {
                reasons.add(RiskSignalRules.PAY_FAILURES);
                v = VelocityRules.max(v, RiskVerdict.CHALLENGE);
            }
        }
        return new Signals(reasons, v, extra);
    }

    /** 本次请求可得的各类身份的规范化值（与黑名单写入同一套规范化）。 */
    private Map<BlockType, String> identityValues(RiskAssessRequest req) {
        Map<BlockType, String> v = new EnumMap<>(BlockType.class);
        Long buyerId = buyerId(req);
        if (buyerId != null) {
            v.put(BlockType.ACCOUNT, String.valueOf(buyerId));
        }
        putIfValid(v, BlockType.EMAIL_DOMAIN, req.email());
        putIfValid(v, BlockType.IP, req.ip());
        putIfValid(v, BlockType.DEVICE, req.deviceId());
        if (req.addressId() != null) {
            String nh = addressNormalizedHash(buyerId, req.addressId());
            if (nh != null) {
                v.put(BlockType.ADDRESS, nh);
            }
        }
        Map<String, String> attrs = req.attributes() == null ? Map.of() : req.attributes();
        String payType = attrs.get(ATTR_PAYMENT_TYPE);
        String payHash = attrs.get(ATTR_PAYMENT_HASH);
        if (payType != null && payHash != null) {
            putIfValid(v, BlockType.CARD, payType + ":" + payHash);
        }
        return v;
    }

    private static void putIfValid(Map<BlockType, String> v, BlockType type, String raw) {
        String n = RiskValues.normalize(type, raw);
        if (n != null) {
            v.put(type, n);
        }
    }

    /** 计频维度的身份哈希；ACCOUNT 维度对游客按邮箱计（同一邮箱反复发验证码 / 注册），短信按手机号哈希计。 */
    private String velocityHash(String dim, Map<BlockType, String> values, RiskAssessRequest req) {
        BlockType type = BlockType.valueOf(dim);
        String n = values.get(type);
        if (n == null
                && type == BlockType.ACCOUNT
                && req.email() != null
                && !req.email().isBlank()) {
            n = "email:" + req.email().trim().toLowerCase(java.util.Locale.ROOT);
        }
        // 短信验证码的游客按手机号哈希计（cn-#27：请求不带邮箱，不带明文手机号）
        String phoneHash = req.attributes() == null ? null : req.attributes().get("phoneHash");
        if (n == null && type == BlockType.ACCOUNT && phoneHash != null && !phoneHash.isBlank()) {
            n = "phone:" + phoneHash;
        }
        return n == null ? null : RiskValues.hash(keys.hmacKey(), type, n);
    }

    private static Long buyerId(RiskAssessRequest req) {
        if ("BUYER".equals(req.actorType())
                && req.actorId() != null
                && req.actorId().matches("\\d{1,19}")) {
            return Long.parseLong(req.actorId());
        }
        return null;
    }

    private String addressNormalizedHash(Long buyerId, long addressId) {
        UserAddressRow row = addresses.selectOne(new QueryWrapper<UserAddressRow>()
                .select("normalized_hash")
                .eq("id", addressId)
                .eq(buyerId != null, "user_id", buyerId));
        return row == null ? null : row.normalizedHash;
    }

    private static int score(RiskVerdict v) {
        return switch (v) {
            case ALLOW -> 0;
            case CHALLENGE -> 60;
            case BLOCK -> 100;
        };
    }

    /** INSERT IGNORE：并发的同一 requestId 以先写入的为准。 */
    private RiskAssessment persist(RiskAssessRequest req, RiskAssessment result) {
        try {
            Integer inserted = newTx.execute(st -> jdbc.sql("""
                            INSERT IGNORE INTO risk_decision
                              (id, scene, actor_type, actor_id, decision, reasons, score, ip, device_id, biz_no,
                               request_id, created_at)
                            VALUES (:id, :scene, :actorType, :actorId, :decision, :reasons, :score, :ip, :deviceId,
                                    :bizNo, :requestId, :createdAt)""")
                    .param("id", ids.nextId())
                    .param("scene", req.scene().name())
                    .param("actorType", truncate(req.actorType() == null ? "VISITOR" : req.actorType(), 16))
                    .param("actorId", truncate(req.actorId() == null ? "-" : req.actorId(), 64))
                    .param("decision", result.verdict().name())
                    .param("reasons", json.writeValueAsString(result.reasonCodes()))
                    .param("score", result.score())
                    .param("ip", truncate(req.ip(), 45))
                    .param("deviceId", truncate(req.deviceId(), 64))
                    .param("bizNo", truncate(req.bizNo(), 64))
                    .param("requestId", req.requestId())
                    .param("createdAt", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .update());
            if (inserted != null && inserted == 0) {
                RiskAssessment first = findPrevious(req.requestId());
                if (first != null) {
                    return first;
                }
            }
            linkIdentities(req);
        } catch (RuntimeException e) {
            log.warn(
                    "risk decision not recorded: scene={} cause={}",
                    req.scene(),
                    e.getClass().getSimpleName());
        }
        return result;
    }

    /**
     * 合并身份关联（变更 iteration-4 #323）：买家请求带的地址 / 设备 / 支付方式身份登记到 risk_identity_link，退款风险据此合并同一身份下的账号。
     * 写入失败只告警。
     */
    /**
     * 参与合并身份关联的身份类型（变更 iteration-4 #393）。生产缺省地址、设备、支付方式；dev / staging 用 stripe-mock，
     * 所有测试卡的支付方式指纹相同，关联卡指纹会把全部测试买家并成一人（主流风控也只用正式环境数据做关联），
     * 由部署环境 RISK_IDENTITY_LINK_TYPES=ADDRESS,DEVICE 去掉 CARD。
     */
    private Set<BlockType> linkTypes = EnumSet.of(BlockType.ADDRESS, BlockType.DEVICE, BlockType.CARD);

    @Autowired
    void setLinkTypes(@Value("${shop.risk.identity-link.types:ADDRESS,DEVICE,CARD}") String types) {
        this.linkTypes = parseLinkTypes(types);
    }

    static Set<BlockType> parseLinkTypes(String types) {
        EnumSet<BlockType> out = EnumSet.noneOf(BlockType.class);
        for (String t : types == null ? new String[0] : types.split(",")) {
            String n = t.trim().toUpperCase(java.util.Locale.ROOT);
            if (n.equals("ADDRESS") || n.equals("DEVICE") || n.equals("CARD")) {
                out.add(BlockType.valueOf(n));
            }
        }
        return out;
    }

    private void linkIdentities(RiskAssessRequest req) {
        Long buyer = buyerId(req);
        if (buyer == null) {
            return;
        }
        try {
            Map<BlockType, String> values = identityValues(req);
            LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            for (BlockType t : List.of(BlockType.ADDRESS, BlockType.DEVICE, BlockType.CARD)) {
                if (!linkTypes.contains(t)) {
                    continue;
                }
                String n = values.get(t);
                if (n == null) {
                    continue;
                }
                newTx.executeWithoutResult(st -> jdbc.sql("""
                                INSERT INTO risk_identity_link (identity_type, identity_hash, user_id, first_seen_at, last_seen_at)
                                VALUES (:t, :h, :u, :now, :now) ON DUPLICATE KEY UPDATE last_seen_at = VALUES(last_seen_at)""")
                        .param("t", t.name())
                        .param("h", RiskValues.hash(keys.hmacKey(), t, n))
                        .param("u", buyer)
                        .param("now", now)
                        .update());
            }
        } catch (RuntimeException e) {
            log.warn("risk identity link not recorded: cause={}", e.getClass().getSimpleName());
        }
    }

    private RiskAssessment view(RiskDecisionRow row) {
        RiskVerdict v = RiskVerdict.valueOf(row.decision);
        return new RiskAssessment(v, json.readValue(row.reasons, LIST), row.score == null ? 0 : row.score, null);
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---------- 其余接口 ----------

    /**
     * 人机验证（变更 iteration-4 #300）：未启用恒 false（不回写）；启用时经 channel-open 校验令牌（一次性，Cloudflare 防重放），
     * 通过后条件回写本 requestId 的 CHALLENGE 判定 challenge_passed = 1（只认 decision = CHALLENGE 且尚未回写的记录；
     * 没有判定记录的调用方自有计数场景（如营销优惠码）只返回校验结果）。
     */
    @Override
    public boolean verifyChallenge(String requestId, String challengeToken, String ip) {
        if (!human.enabled()) {
            return false;
        }
        HumanVerificationApi.Verification v = human.verify(challengeToken, ip);
        if (!v.success()) {
            return false;
        }
        if (requestId != null && !requestId.isBlank()) {
            try {
                newTx.executeWithoutResult(
                        st -> jdbc.sql("""
                                UPDATE risk_decision SET challenge_passed = 1
                                 WHERE request_id = :requestId AND decision = 'CHALLENGE' AND challenge_passed IS NULL""").param("requestId", requestId).update());
            } catch (RuntimeException e) {
                log.warn("challenge_passed not recorded: cause={}", e.getClass().getSimpleName());
            }
        }
        return true;
    }

    @Override
    public ChallengeConfig challengeConfig() {
        return new ChallengeConfig(human.provider(), human.siteKey());
    }

    /** 各哈希与同类型黑名单的 value_hash 相同，调用方可直接用于合并计数。 */
    @Override
    public IdentityKeys identityKeys(Long buyerId, Long addressId, String deviceId, PaymentIdentity paymentIdentity) {
        byte[] k = keys.hmacKey();
        String account = buyerId == null ? null : RiskValues.hash(k, BlockType.ACCOUNT, String.valueOf(buyerId));
        String address = null;
        if (addressId != null) {
            String nh = addressNormalizedHash(buyerId, addressId);
            address = nh == null ? null : RiskValues.hash(k, BlockType.ADDRESS, nh);
        }
        String payment = null;
        if (paymentIdentity != null && paymentIdentity.type() != null && paymentIdentity.hash() != null) {
            String n = RiskValues.normalize(BlockType.CARD, paymentIdentity.type() + ":" + paymentIdentity.hash());
            payment = n == null ? null : RiskValues.hash(k, BlockType.CARD, n);
        }
        String dn = RiskValues.normalize(BlockType.DEVICE, deviceId);
        String device = dn == null ? null : RiskValues.hash(k, BlockType.DEVICE, dn);
        return new IdentityKeys(account, address, payment, device);
    }

    /** 退款风险分与滥用名单（迭代 3 切片 3：refund_risk 与售后事件计数，见 {@link RefundRiskService}）。 */
    @Override
    public RefundRiskView refundRisk(long buyerId) {
        return refundRisks.view(buyerId);
    }

    @Override
    public boolean isBlocked(BlockType type, String rawValue) {
        if (type == null) {
            return false;
        }
        String n = RiskValues.normalize(type, rawValue);
        if (n == null) {
            return false;
        }
        Map<BlockType, String> one = new LinkedHashMap<>();
        one.put(type, n);
        return !blocklist.hits(one).isEmpty();
    }
}
