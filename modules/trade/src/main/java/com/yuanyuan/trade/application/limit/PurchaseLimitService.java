package com.yuanyuan.trade.application.limit;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.trade.api.CountDimension;
import com.yuanyuan.trade.api.LimitScope;
import com.yuanyuan.trade.api.LimitWindow;
import com.yuanyuan.trade.api.PurchaseLimitApi;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.LimitRule;
import com.yuanyuan.trade.infrastructure.PurchaseLimitMapper;
import com.yuanyuan.trade.infrastructure.PurchaseLimitRow;
import com.yuanyuan.trade.infrastructure.PurchaseRecordMapper;
import com.yuanyuan.trade.infrastructure.PurchaseRecordRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import com.yuanyuan.user.api.AuditApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;

/**
 * 限购（专题“防恶意占库存与限购”§3）：规则维护与前台展示（PurchaseLimitApi）、计价 LIMIT_CHECK 的只读校验、提交时的原子计数
 * （Redis Lua 对全部维度“校验 + 累加”，与落单同事务；事务回滚时 afterCompletion 扣回）、关单返还、付款前按支付方式身份（CARD）复核。
 * purchase_record 是事实来源，Redis 计数缺失时按它重建。
 */
@Service
public class PurchaseLimitService implements PurchaseLimitApi {

    static final String KEY_PREFIX = "trade:limit:";
    private static final Duration COUNTER_TTL = Duration.ofDays(400);

    /** KEYS = 计数键；ARGV[1] = 数量；ARGV[2..] = 每个键的上限。任一超限返回 0，否则全部累加返回 1。 */
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local q = tonumber(ARGV[1])
            for i, k in ipairs(KEYS) do
              local cur = tonumber(redis.call('GET', k) or '0')
              if cur + q > tonumber(ARGV[i + 1]) then return 0 end
            end
            for i, k in ipairs(KEYS) do redis.call('INCRBYFLOAT', k, q) end
            return 1""", Long.class);

    private final PurchaseLimitMapper limits;
    private final PurchaseRecordMapper records;
    private final TradeSqlMapper sql;
    private final StringRedisTemplate redis;
    private final IdGenerator ids;
    private final AuditApi audit;
    private final Clock clock;
    private final SysConfig config;
    private final LocalCacheInvalidation invalidation;

    /** 只读校验与展示用的生效规则缓存（变更 iteration-5 #847）；提交计数与付款前复核不用它。 */
    private record CachedRules(List<LimitRule> rules, Instant expiresAt) {}

    static final String RULES_TOPIC = "trade.limit-rules";
    static final String RULES_CACHE_KEY = "trade.limit.rules-cache-seconds";

    private volatile CachedRules cachedRules;

    PurchaseLimitService(
            PurchaseLimitMapper limits,
            PurchaseRecordMapper records,
            TradeSqlMapper sql,
            StringRedisTemplate redis,
            IdGenerator ids,
            AuditApi audit,
            Clock clock,
            SysConfig config,
            LocalCacheInvalidation invalidation) {
        this.limits = limits;
        this.records = records;
        this.sql = sql;
        this.redis = redis;
        this.ids = ids;
        this.audit = audit;
        this.clock = clock;
        this.config = config;
        this.invalidation = invalidation;
        invalidation.subscribe(RULES_TOPIC, payload -> cachedRules = null);
    }

    // ---------------------------------------------------------------- 买家身份与行

    /** 计数身份：地址与设备为 SHA-256；卡指纹在付款前回填（不参与提交时计数）。 */
    public record BuyerIdentity(long userId, String addressHash, String deviceHash) {}

    /** @param itemId 提交时为预生成的订单行 id，校验时为 0 */
    public record LimitLine(
            String lineKey,
            String orderNo,
            long itemId,
            long sellerId,
            long offerId,
            long productId,
            long categoryId,
            Quantity quantity) {}

    /**
     * 行的限购判定。文案由调用方按 limit 与 perCustomer 选 key（结算页警告 price.warning.LIMIT_EXCEEDED.perOrder / perCustomer，
     * 提示文案 I18N #233）；原英文说明字段 message 没有消费方，第二阶段 · 交易去掉（iteration-4 #291）。
     *
     * @param limit       决定 maxPurchasable 的那条规则的上限（每单或每人）
     * @param perCustomer 决定上限的是每人限购（否则每单）
     */
    public record LineVerdict(String lineKey, Quantity maxPurchasable, Quantity limit, boolean perCustomer) {
        public boolean exceeded(Quantity q) {
            return maxPurchasable != null && q.compareTo(maxPurchasable) > 0;
        }
    }

    // ---------------------------------------------------------------- 只读校验

    /** 当前生效的规则（直接读库）：提交计数用，不能读到陈旧规则。 */
    public List<LimitRule> activeRules(Instant at) {
        return loadActive().stream().filter(r -> r.activeAt(at)).toList();
    }

    private List<LimitRule> loadActive() {
        return limits.selectList(new QueryWrapper<PurchaseLimitRow>().eq("status", "ACTIVE")).stream()
                .map(PurchaseLimitService::toRule)
                .toList();
    }

    /**
     * 只读校验与展示用的生效规则：进程内缓存 {@code trade.limit.rules-cache-seconds}（sys_config，缺省 30，0 不缓存）秒，
     * 保存规则后本实例立即失效、其他实例经 {@link LocalCacheInvalidation} 失效（广播丢失最多陈旧一个周期）。
     * 缓存的是全部 ACTIVE 规则，按 at 过滤生效时段，定时生效的规则不受缓存影响。提交时 {@link #reserve} 直接读库，最终以它为准。
     */
    List<LimitRule> cachedActiveRules(Instant at) {
        int seconds = config.getInt(RULES_CACHE_KEY, 30);
        if (seconds <= 0) {
            return activeRules(at);
        }
        Instant now = clock.instant();
        CachedRules c = cachedRules;
        if (c == null || !now.isBefore(c.expiresAt())) {
            c = new CachedRules(loadActive(), now.plusSeconds(seconds));
            cachedRules = c;
        }
        return c.rules().stream().filter(r -> r.activeAt(at)).toList();
    }

    /**
     * 按 offer 汇总数量校验单笔上限与每人周期限购（ACCOUNT / ADDRESS / DEVICE 合并取最大已购），返回每行的最大可买数量与提示。
     * 无规则覆盖的行 maxPurchasable 为空。
     */
    public Map<String, LineVerdict> check(BuyerIdentity who, List<LimitLine> lines, Instant at) {
        return check(who, lines, at, cachedActiveRules(at));
    }

    private Map<String, LineVerdict> check(
            BuyerIdentity who, List<LimitLine> lines, Instant at, List<LimitRule> rules) {
        // 同一规则覆盖多行时已购数量只查一次（规则 + 周期，身份在一次调用内不变）
        Map<String, BigDecimal> usedMemo = new HashMap<>();
        Map<Long, Quantity> qtyByOffer = new HashMap<>();
        lines.forEach(l -> qtyByOffer.merge(l.offerId(), l.quantity(), Quantity::plus));
        Map<String, LineVerdict> out = new LinkedHashMap<>();
        for (LimitLine l : lines) {
            Quantity others = qtyByOffer.get(l.offerId()).minus(l.quantity());
            Quantity max = null;
            Quantity limit = null;
            boolean perCustomer = false;
            for (LimitRule r : rules) {
                if (!r.covers(l.sellerId(), l.offerId(), l.productId(), l.categoryId())) {
                    continue;
                }
                if (r.perOrderMax() != null) {
                    Quantity m = r.perOrderMax().minus(others);
                    if (max == null || m.compareTo(max) < 0) {
                        max = m;
                        limit = r.perOrderMax();
                        perCustomer = false;
                    }
                }
                if (r.counts() && who != null) {
                    BigDecimal used = usedMemo.computeIfAbsent(
                            r.id() + "|" + r.windowKey(at), k -> used(r, who, r.windowKey(at), null));
                    Quantity m = new Quantity(r.perBuyerMax().value().subtract(used)).minus(others);
                    if (max == null || m.compareTo(max) < 0) {
                        max = m;
                        limit = r.perBuyerMax();
                        perCustomer = true;
                    }
                }
            }
            if (max != null && max.isNegative()) {
                max = Quantity.ZERO;
            }
            out.put(l.lineKey(), new LineVerdict(l.lineKey(), max, limit, perCustomer));
        }
        return out;
    }

    private BigDecimal used(LimitRule r, BuyerIdentity who, String window, String excludeParent) {
        BigDecimal used = BigDecimal.ZERO;
        for (Map.Entry<CountDimension, String> e : dimensionValues(r, who).entrySet()) {
            BigDecimal v = sql.countedQuantity(r.id(), window, e.getKey(), e.getValue(), excludeParent);
            if (v != null && v.compareTo(used) > 0) {
                used = v;
            }
        }
        return used;
    }

    private static Map<CountDimension, String> dimensionValues(LimitRule r, BuyerIdentity who) {
        Map<CountDimension, String> m = new LinkedHashMap<>();
        if (r.dimensions().contains(CountDimension.ACCOUNT)) {
            m.put(CountDimension.ACCOUNT, String.valueOf(who.userId()));
        }
        if (r.dimensions().contains(CountDimension.ADDRESS) && who.addressHash() != null) {
            m.put(CountDimension.ADDRESS, who.addressHash());
        }
        if (r.dimensions().contains(CountDimension.DEVICE) && who.deviceHash() != null) {
            m.put(CountDimension.DEVICE, who.deviceHash());
        }
        return m;
    }

    // ---------------------------------------------------------------- 提交时计数

    /**
     * 提交事务内调用：先校验单笔上限，再对每条计数规则的全部维度原子“校验 + 累加”，并写 purchase_record（COUNTED）。
     * 当前事务回滚时扣回 Redis 计数（afterCompletion）。超限抛 TRADE_LIMIT_EXCEEDED。
     */
    @Transactional
    public void reserve(String parentOrderNo, BuyerIdentity who, List<LimitLine> lines, Instant at) {
        List<LimitRule> rules = activeRules(at);
        Map<String, LineVerdict> verdicts = check(who, lines, at, rules);
        for (LimitLine l : lines) {
            if (verdicts.get(l.lineKey()).exceeded(l.quantity())) {
                throw new BizException(TradeError.TRADE_LIMIT_EXCEEDED);
            }
        }
        List<Runnable> undo = new ArrayList<>();
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try {
            for (LimitLine l : lines) {
                for (LimitRule r : rules) {
                    if (!r.counts() || !r.covers(l.sellerId(), l.offerId(), l.productId(), l.categoryId())) {
                        continue;
                    }
                    String window = r.windowKey(at);
                    Map<CountDimension, String> dims = dimensionValues(r, who);
                    List<String> keys = new ArrayList<>();
                    List<String> args = new ArrayList<>();
                    args.add(l.quantity().value().toPlainString());
                    for (Map.Entry<CountDimension, String> e : dims.entrySet()) {
                        String key = KEY_PREFIX + r.id() + ":" + window + ":" + e.getKey() + ":" + e.getValue();
                        seed(key, r, window, e.getKey(), e.getValue());
                        keys.add(key);
                        args.add(r.perBuyerMax().value().toPlainString());
                    }
                    if (keys.isEmpty()) {
                        continue;
                    }
                    Long ok = redis.execute(RESERVE, keys, args.toArray());
                    if (ok == null || ok == 0L) {
                        throw new BizException(TradeError.TRADE_LIMIT_EXCEEDED);
                    }
                    BigDecimal q = l.quantity().value();
                    undo.add(() -> keys.forEach(
                            k -> redis.opsForValue().increment(k, q.negate().doubleValue())));
                    PurchaseRecordRow rec = new PurchaseRecordRow();
                    rec.id = ids.nextId();
                    rec.limitId = r.id();
                    rec.windowKey = window;
                    rec.parentOrderNo = parentOrderNo;
                    rec.orderNo = l.orderNo();
                    rec.itemId = l.itemId();
                    rec.offerId = l.offerId();
                    rec.productId = l.productId();
                    rec.userId = who.userId();
                    rec.addressHash = who.addressHash();
                    rec.deviceHash = who.deviceHash();
                    rec.quantity = q;
                    rec.status = "COUNTED";
                    rec.createdAt = now;
                    rec.updatedAt = now;
                    records.insert(rec);
                }
            }
        } catch (RuntimeException e) {
            undo.forEach(Runnable::run);
            throw e;
        }
        if (!undo.isEmpty() && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        undo.forEach(Runnable::run);
                    }
                }
            });
        }
    }

    /** 计数键不存在时按 purchase_record 重建（SET NX）。 */
    private void seed(String key, LimitRule r, String window, CountDimension d, String value) {
        if (Boolean.TRUE.equals(redis.hasKey(key))) {
            return;
        }
        BigDecimal counted = sql.countedQuantity(r.id(), window, d, value, null);
        redis.opsForValue()
                .setIfAbsent(key, (counted == null ? BigDecimal.ZERO : counted).toPlainString(), COUNTER_TTL);
    }

    /** 关单（未支付）返还：purchase_record 置 RETURNED，Redis 计数扣回。与关单同事务；Redis 在提交后扣回。 */
    @Transactional
    public void release(String parentOrderNo, String orderNo) {
        List<PurchaseRecordRow> counted = records.selectList(new QueryWrapper<PurchaseRecordRow>()
                .eq("parent_order_no", parentOrderNo)
                .eq("order_no", orderNo)
                .eq("status", "COUNTED"));
        if (counted.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        sql.returnPurchaseRecords(parentOrderNo, orderNo, now);
        Runnable decr = () -> {
            for (PurchaseRecordRow rec : counted) {
                double q = -rec.quantity.doubleValue();
                for (String key : keysOf(rec)) {
                    if (Boolean.TRUE.equals(redis.hasKey(key))) {
                        redis.opsForValue().increment(key, q);
                    }
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    decr.run();
                }
            });
        } else {
            decr.run();
        }
    }

    private static List<String> keysOf(PurchaseRecordRow rec) {
        List<String> keys = new ArrayList<>();
        String p = KEY_PREFIX + rec.limitId + ":" + rec.windowKey + ":";
        keys.add(p + CountDimension.ACCOUNT + ":" + rec.userId);
        if (rec.addressHash != null) {
            keys.add(p + CountDimension.ADDRESS + ":" + rec.addressHash);
        }
        if (rec.deviceHash != null) {
            keys.add(p + CountDimension.DEVICE + ":" + rec.deviceHash);
        }
        return keys;
    }

    /**
     * 付款确认前按支付方式身份复核（CountDimension.CARD）：同一身份在本父单之外已计入的数量 + 本父单数量不得超过每人上限。
     * 通过时回填 card_fingerprint。返回是否允许。
     */
    @Transactional
    public boolean checkCard(String parentOrderNo, String paymentIdentityHash) {
        if (paymentIdentityHash == null || paymentIdentityHash.isBlank()) {
            return true;
        }
        List<PurchaseRecordRow> mine = records.selectList(new QueryWrapper<PurchaseRecordRow>()
                .eq("parent_order_no", parentOrderNo)
                .eq("status", "COUNTED"));
        Map<Long, PurchaseLimitRow> rules = new HashMap<>();
        Map<String, BigDecimal> qtyByRuleWindow = new HashMap<>();
        for (PurchaseRecordRow r : mine) {
            qtyByRuleWindow.merge(r.limitId + "|" + r.windowKey, r.quantity, BigDecimal::add);
        }
        for (Map.Entry<String, BigDecimal> e : qtyByRuleWindow.entrySet()) {
            String[] parts = e.getKey().split("\\|", 2);
            long limitId = Long.parseLong(parts[0]);
            PurchaseLimitRow row = rules.computeIfAbsent(limitId, limits::selectById);
            if (row == null || row.perBuyerMax == null) {
                continue;
            }
            LimitRule rule = toRule(row);
            if (!rule.dimensions().contains(CountDimension.CARD)) {
                continue;
            }
            BigDecimal used =
                    sql.countedQuantity(limitId, parts[1], CountDimension.CARD, paymentIdentityHash, parentOrderNo);
            if ((used == null ? BigDecimal.ZERO : used).add(e.getValue()).compareTo(row.perBuyerMax) > 0) {
                return false;
            }
        }
        sql.fillCardFingerprint(
                parentOrderNo, paymentIdentityHash, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        return true;
    }

    // ---------------------------------------------------------------- PurchaseLimitApi

    /**
     * 新建或修改限购规则（后台）：校验后写入（计数维度为空时取全部维度，修改按 version 条件更新，冲突报 concurrentChange），
     * 记审计（前后对比），事务提交后清本机规则缓存并广播其他节点失效。
     */
    @Override
    @Transactional
    public long save(PurchaseLimitCommand cmd) {
        validate(cmd);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        PurchaseLimitRow row = cmd.id() == null ? new PurchaseLimitRow() : limits.selectById(cmd.id());
        if (row == null || (cmd.id() != null && row.sellerId != cmd.sellerId())) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "notFound"));
        }
        Map<String, Object> before = cmd.id() == null ? Map.of() : describe(row);
        boolean create = cmd.id() == null;
        if (create) {
            row.id = ids.nextId();
            row.createdAt = now;
            row.version = 0;
        }
        row.sellerId = cmd.sellerId();
        row.scopeType = cmd.scope().name();
        row.scopeId = cmd.scope() == LimitScope.GLOBAL ? 0L : cmd.scopeId();
        row.perOrderMax = cmd.perOrderMax() == null ? null : cmd.perOrderMax().value();
        row.perBuyerMax = cmd.perBuyerMax() == null ? null : cmd.perBuyerMax().value();
        row.windowType = cmd.window() == null ? null : cmd.window().name();
        Set<CountDimension> dims = cmd.dimensions() == null || cmd.dimensions().isEmpty()
                ? EnumSet.allOf(CountDimension.class)
                : cmd.dimensions();
        row.countDimensions =
                TradeJson.write(dims.stream().map(Enum::name).sorted().toList());
        row.refundReturns = cmd.refundReturns();
        row.hot = cmd.hot();
        row.startAt = cmd.startAt() == null ? null : LocalDateTime.ofInstant(cmd.startAt(), ZoneOffset.UTC);
        row.endAt = cmd.endAt() == null ? null : LocalDateTime.ofInstant(cmd.endAt(), ZoneOffset.UTC);
        row.priority = cmd.priority();
        row.status = "ACTIVE";
        row.operatorId = cmd.operatorId();
        row.updatedAt = now;
        if (create) {
            limits.insert(row);
        } else {
            int expected = row.version;
            row.version = expected + 1;
            int n = limits.update(
                    row, new QueryWrapper<PurchaseLimitRow>().eq("id", row.id).eq("version", expected));
            if (n == 0) {
                throw new BizException(
                        TradeError.TRADE_LIMIT_RULE_INVALID,
                        MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "concurrentChange"));
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("before", before);
        detail.put("after", describe(row));
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                cmd.operatorId(),
                cmd.sellerId(),
                create ? "trade.limit.create" : "trade.limit.update",
                "PURCHASE_LIMIT",
                String.valueOf(row.id),
                detail,
                null,
                null));
        afterCommit(() -> {
            cachedRules = null;
            invalidation.broadcast(RULES_TOPIC, "*");
        });
        return row.id;
    }

    private static Map<String, Object> describe(PurchaseLimitRow r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scope", r.scopeType + ":" + r.scopeId);
        m.put("perOrderMax", r.perOrderMax == null ? null : r.perOrderMax.toPlainString());
        m.put("perBuyerMax", r.perBuyerMax == null ? null : r.perBuyerMax.toPlainString());
        m.put("window", r.windowType);
        m.put("hot", r.hot);
        return m;
    }

    static void validate(PurchaseLimitCommand cmd) {
        if (cmd.scope() == null) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "scopeRequired"));
        }
        if (cmd.perOrderMax() == null && cmd.perBuyerMax() == null) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "limitRequired"));
        }
        for (Quantity q : new Quantity[] {cmd.perOrderMax(), cmd.perBuyerMax()}) {
            if (q != null && (!q.isPositive() || !q.isWhole())) {
                throw new BizException(
                        TradeError.TRADE_LIMIT_RULE_INVALID,
                        MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "wholeNumber"));
            }
        }
        if (cmd.perBuyerMax() != null && cmd.window() == null) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "windowRequired"));
        }
        if (cmd.window() == LimitWindow.ACTIVITY && (cmd.startAt() == null || cmd.endAt() == null)) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "activityTimeRequired"));
        }
        if (cmd.startAt() != null && cmd.endAt() != null && !cmd.endAt().isAfter(cmd.startAt())) {
            throw new BizException(
                    TradeError.TRADE_LIMIT_RULE_INVALID,
                    MessageText.variant(TradeError.TRADE_LIMIT_RULE_INVALID, "timeRange"));
        }
    }

    @Override
    public List<PurchaseLimitView> list(long sellerId, LimitScope scope, Long scopeId) {
        QueryWrapper<PurchaseLimitRow> q = new QueryWrapper<PurchaseLimitRow>().eq("seller_id", sellerId);
        if (scope != null) {
            q.eq("scope_type", scope.name());
        }
        if (scopeId != null) {
            q.eq("scope_id", scopeId);
        }
        q.orderByDesc("priority").orderByAsc("id");
        return limits.selectList(q).stream()
                .map(r -> new PurchaseLimitView(
                        r.id,
                        LimitScope.valueOf(r.scopeType),
                        r.scopeId,
                        r.perOrderMax == null ? null : new Quantity(r.perOrderMax),
                        r.perBuyerMax == null ? null : new Quantity(r.perBuyerMax),
                        r.windowType == null ? null : LimitWindow.valueOf(r.windowType),
                        Boolean.TRUE.equals(r.hot),
                        r.status))
                .toList();
    }

    /** 详情页展示：只取 OFFER 级规则与全站默认；类目、产品级规则需要商品快照，在结算校验时生效。 */
    @Override
    public Map<Long, LimitView> getLimitView(List<Long> offerIds, Long userId) {
        Instant at = clock.instant();
        List<LimitRule> rules = cachedActiveRules(at);
        Map<Long, LimitView> out = new LinkedHashMap<>();
        for (Long offerId : offerIds) {
            Quantity perOrder = null;
            Quantity perBuyer = null;
            Quantity remaining = null;
            for (LimitRule r : rules) {
                if (!(r.scope() == LimitScope.GLOBAL || (r.scope() == LimitScope.OFFER && r.scopeId() == offerId))) {
                    continue;
                }
                if (r.perOrderMax() != null
                        && (perOrder == null || r.perOrderMax().compareTo(perOrder) < 0)) {
                    perOrder = r.perOrderMax();
                }
                if (r.perBuyerMax() != null) {
                    if (perBuyer == null || r.perBuyerMax().compareTo(perBuyer) < 0) {
                        perBuyer = r.perBuyerMax();
                    }
                    if (userId != null) {
                        BigDecimal used = sql.countedQuantity(
                                r.id(), r.windowKey(at), CountDimension.ACCOUNT, String.valueOf(userId), null);
                        Quantity rem = new Quantity(r.perBuyerMax()
                                .value()
                                .subtract(used == null ? BigDecimal.ZERO : used)
                                .max(BigDecimal.ZERO));
                        if (remaining == null || rem.compareTo(remaining) < 0) {
                            remaining = rem;
                        }
                    }
                }
            }
            out.put(offerId, new LimitView(offerId, perOrder, perBuyer, remaining));
        }
        return out;
    }

    static LimitRule toRule(PurchaseLimitRow r) {
        List<String> dims = TradeJson.read(r.countDimensions, new TypeReference<List<String>>() {});
        Set<CountDimension> set = dims == null || dims.isEmpty()
                ? EnumSet.allOf(CountDimension.class)
                : dims.stream()
                        .map(CountDimension::valueOf)
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(CountDimension.class)));
        return new LimitRule(
                r.id,
                r.sellerId,
                LimitScope.valueOf(r.scopeType),
                r.scopeId == null ? 0 : r.scopeId,
                r.perOrderMax == null ? null : new Quantity(r.perOrderMax),
                r.perBuyerMax == null ? null : new Quantity(r.perBuyerMax),
                r.windowType == null ? null : LimitWindow.valueOf(r.windowType),
                set,
                Boolean.TRUE.equals(r.refundReturns),
                Boolean.TRUE.equals(r.hot),
                r.startAt == null ? null : r.startAt.toInstant(ZoneOffset.UTC),
                r.endAt == null ? null : r.endAt.toInstant(ZoneOffset.UTC),
                r.priority == null ? 0 : r.priority);
    }

    private static void afterCommit(Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    work.run();
                }
            });
        } else {
            work.run();
        }
    }
}
