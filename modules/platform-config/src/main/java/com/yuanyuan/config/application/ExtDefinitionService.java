package com.yuanyuan.config.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.config.api.ExtDefinitionAdminApi;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.config.domain.ExtDefinitionRules;
import com.yuanyuan.config.infrastructure.ExtDefinitionMapper;
import com.yuanyuan.config.infrastructure.ExtDefinitionRow;
import com.yuanyuan.events.config.ExtDefinitionChanged;
import com.yuanyuan.spi.ext.Capability;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 扩展定义注册表（专题“模型扩展与打标”§4，变更 iteration-5 #350）：先定义后使用；30 秒快照；状态变更按 version 条件更新。
 * 带能力影响的定义双人复核（启用人 ≠ 最后修改草稿的人；改能力 复核人 ≠ 提交人），生效后发 ExtDefinitionChanged，商品模块重算持有该标签的 offer。
 */
@Service
class ExtDefinitionService implements ExtDefinitionAdminApi, ExtDefinitionQueryApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<ExtDefinitionView.EnumOption>> OPTIONS = new TypeReference<>() {};
    private static final TypeReference<Set<String>> SET = new TypeReference<>() {};
    private static final TypeReference<List<String>> LIST = new TypeReference<>() {};
    private static final TypeReference<Map<String, Boolean>> CAPS = new TypeReference<>() {};
    private static final String ACTIVE = ExtDefinitionView.ACTIVE;
    private static final String DEPRECATED = ExtDefinitionView.DEPRECATED;
    private static final String DRAFT = "DRAFT";
    private static final String RETIRED = "RETIRED";

    private final ExtDefinitionMapper defs;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final RefreshingSnapshot<Map<String, ExtDefinitionView>> snapshot;

    ExtDefinitionService(ExtDefinitionMapper defs, ApplicationEventPublisher events, Clock clock) {
        this.defs = defs;
        this.events = events;
        this.clock = clock;
        this.snapshot = new RefreshingSnapshot<>(this::load, Duration.ofSeconds(30), clock, Map.of());
    }

    private Map<String, ExtDefinitionView> load() {
        return defs.selectList(null).stream()
                .map(ExtDefinitionService::view)
                .collect(Collectors.toUnmodifiableMap(ExtDefinitionView::code, Function.identity()));
    }

    @Override
    public Map<String, ExtDefinitionView> all() {
        return snapshot.get();
    }

    @Override
    public Optional<ExtDefinitionView> find(String code) {
        return Optional.ofNullable(snapshot.get().get(code));
    }

    @Override
    @Transactional
    public String define(DefineCommand cmd) {
        ExtDefinitionRules.validate(cmd);
        requireAudience(cmd);
        ExtDefinitionRow r = defs.selectById(cmd.code());
        LocalDateTime now = now();
        if (r == null) {
            r = new ExtDefinitionRow();
            r.code = cmd.code();
            fill(r, cmd);
            r.ownerType = "PLATFORM";
            r.ownerId = 0L;
            r.status = DRAFT;
            r.version = 1;
            r.effectiveFrom = now;
            r.createdBy = cmd.operatorId();
            r.createdAt = now;
            r.updatedAt = now;
            defs.insert(r);
        } else {
            requireStatus(r, DRAFT);
            fill(r, cmd);
            int n = defs.update(
                    null,
                    new UpdateWrapper<ExtDefinitionRow>()
                            .eq("code", r.code)
                            .eq("version", r.version)
                            .set("kind", r.kind)
                            .set("value_type", r.valueType)
                            .set("enum_values", r.enumValues)
                            .set("targets", r.targets)
                            .set("writable_by", r.writableBy)
                            .set("buyer_visible", r.buyerVisible)
                            .set("seller_visible", r.sellerVisible)
                            .set("propagate", r.propagate)
                            .set("capabilities", r.capabilities)
                            .set("audience_tag", r.audienceTag)
                            .set("required_on_purchase", r.requiredOnPurchase)
                            .set("max_length", r.maxLength)
                            // 改草稿的人视为创建人：否则甲创建、乙填能力后甲启用，就绕过了双人复核
                            .set("created_by", cmd.operatorId())
                            .set("version", r.version + 1)
                            .set("updated_at", now));
            if (n == 0) {
                throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
            }
        }
        afterCommitInvalidate();
        return cmd.code();
    }

    @Override
    @Transactional
    public void activate(String code, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requireStatus(r, DRAFT);
        boolean restricts = r.audienceTag != null || Capability.denyMask(readOr(r.capabilities, CAPS, null)) != 0;
        if (restricts && Objects.equals(r.createdBy, operatorId)) {
            throw new BizException(ConfigError.CONFIG_EXT_SAME_REVIEWER);
        }
        move(r, expectedVersion, w -> w.set("status", ACTIVE).set("effective_from", now()));
        changed(code, expectedVersion + 1, ACTIVE);
    }

    @Override
    @Transactional
    public void deprecate(String code, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requireStatus(r, ACTIVE);
        requireNotBuiltIn(code);
        requireNotAudience(code);
        move(r, expectedVersion, w -> w.set("status", DEPRECATED));
        changed(code, expectedVersion + 1, DEPRECATED);
    }

    @Override
    @Transactional
    public void retire(String code, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requireStatus(r, DEPRECATED);
        move(r, expectedVersion, w -> w.set("status", RETIRED).set("effective_to", now()));
        changed(code, expectedVersion + 1, RETIRED);
    }

    @Override
    @Transactional
    public void proposeCapabilities(
            String code, Map<String, Boolean> capabilities, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requireStatus(r, ACTIVE);
        ExtDefinitionRules.validateCapabilities(capabilities);
        String pending = JSON.writeValueAsString(capabilities == null ? Map.of() : capabilities);
        move(r, expectedVersion, w -> w.set("pending_capabilities", pending).set("pending_by", operatorId));
    }

    @Override
    @Transactional
    public void approveCapabilities(String code, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requirePending(r);
        if (Objects.equals(r.pendingBy, operatorId)) {
            throw new BizException(ConfigError.CONFIG_EXT_SAME_REVIEWER);
        }
        move(
                r,
                expectedVersion,
                w -> w.set("capabilities", r.pendingCapabilities)
                        .set("pending_capabilities", null)
                        .set("pending_by", null));
        changed(code, expectedVersion + 1, r.status);
    }

    @Override
    @Transactional
    public void rejectCapabilities(String code, int expectedVersion, long operatorId) {
        ExtDefinitionRow r = require(code);
        requirePending(r);
        move(r, expectedVersion, w -> w.set("pending_capabilities", null).set("pending_by", null));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExtDefinitionView> list(String target) {
        return defs.selectList(null).stream()
                .map(ExtDefinitionService::view)
                .filter(v -> target == null || target.isBlank() || v.appliesTo(target))
                .sorted(Comparator.comparing(ExtDefinitionView::code))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ExtDefinitionView get(String code) {
        return view(require(code));
    }

    private void move(ExtDefinitionRow r, int expectedVersion, Consumer<UpdateWrapper<ExtDefinitionRow>> sets) {
        UpdateWrapper<ExtDefinitionRow> w = new UpdateWrapper<ExtDefinitionRow>()
                .eq("code", r.code)
                .eq("version", expectedVersion)
                .set("version", expectedVersion + 1)
                .set("updated_at", now());
        sets.accept(w);
        if (defs.update(null, w) == 0) {
            throw new BizException(ConfigError.CONFIG_VERSION_CONFLICT);
        }
        afterCommitInvalidate();
    }

    private void changed(String code, int version, String status) {
        events.publishEvent(new ExtDefinitionChanged(
                DomainEvent.newEventId(), code, clock.instant(), code, version, status, BizCoded.NONE));
    }

    private void requireStatus(ExtDefinitionRow r, String status) {
        if (!status.equals(r.status)) {
            throw new BizException(ConfigError.CONFIG_EXT_ILLEGAL_STATE);
        }
    }

    /** 受众引用的必须是已登记、可打在会员上的标签；引用自己（如 plat.test）时自己也要适用于会员。 */
    private void requireAudience(DefineCommand cmd) {
        if (!ExtDefinitionRules.hasAudience(cmd)) {
            return;
        }
        String audience = cmd.audienceTag();
        boolean ok;
        if (audience.equals(cmd.code())) {
            ok = cmd.targets().contains(ExtDefinitionView.USER);
        } else {
            ExtDefinitionRow a = defs.selectById(audience);
            ok = a != null
                    && ACTIVE.equals(a.status)
                    && "TAG".equals(a.kind)
                    && view(a).appliesTo(ExtDefinitionView.USER);
        }
        if (!ok) {
            throw new BizException(
                    ConfigError.CONFIG_EXT_INVALID, MessageText.variant(ConfigError.CONFIG_EXT_INVALID, "audience"));
        }
    }

    /** plat.test 由代码直接使用（下单打标、统计排除），不能废弃或退役。 */
    private static void requireNotBuiltIn(String code) {
        if (ExtAudience.TEST.equals(code)) {
            throw new BizException(
                    ConfigError.CONFIG_EXT_ILLEGAL_STATE,
                    MessageText.variant(ConfigError.CONFIG_EXT_ILLEGAL_STATE, "builtIn"));
        }
    }

    /** 还有商品标签以它为受众时不能废弃：废弃后不能再给会员打标，商品就没人能买了。 */
    private void requireNotAudience(String code) {
        Long used = defs.selectCount(new QueryWrapper<ExtDefinitionRow>()
                .eq("audience_tag", code)
                .ne("code", code)
                .in("status", ACTIVE, DEPRECATED));
        if (used != null && used > 0) {
            throw new BizException(
                    ConfigError.CONFIG_EXT_ILLEGAL_STATE,
                    MessageText.variant(ConfigError.CONFIG_EXT_ILLEGAL_STATE, "audienceInUse"));
        }
    }

    private void requirePending(ExtDefinitionRow r) {
        if (r.pendingCapabilities == null) {
            throw new BizException(
                    ConfigError.CONFIG_EXT_ILLEGAL_STATE,
                    MessageText.variant(ConfigError.CONFIG_EXT_ILLEGAL_STATE, "noPending"));
        }
    }

    private ExtDefinitionRow require(String code) {
        ExtDefinitionRow r = defs.selectById(code);
        if (r == null) {
            throw new BizException(ConfigError.CONFIG_EXT_NOT_FOUND);
        }
        return r;
    }

    private void afterCommitInvalidate() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    snapshot.invalidate();
                }
            });
        } else {
            snapshot.invalidate();
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static void fill(ExtDefinitionRow r, DefineCommand c) {
        r.kind = c.kind();
        r.valueType = c.valueType();
        r.enumValues =
                c.enumValues() == null || c.enumValues().isEmpty() ? null : JSON.writeValueAsString(c.enumValues());
        r.targets = JSON.writeValueAsString(c.targets());
        r.writableBy = JSON.writeValueAsString(c.writableBy());
        r.buyerVisible = c.buyerVisible() ? 1 : 0;
        r.sellerVisible = c.sellerVisible() ? 1 : 0;
        r.propagate = c.propagate() == null || c.propagate().isEmpty() ? null : JSON.writeValueAsString(c.propagate());
        r.capabilities = c.capabilities() == null || c.capabilities().isEmpty()
                ? null
                : JSON.writeValueAsString(c.capabilities());
        r.requiredOnPurchase = c.requiredOnPurchase() ? 1 : 0;
        r.maxLength = c.maxLength();
        r.audienceTag = ExtDefinitionRules.hasAudience(c) ? c.audienceTag() : null;
    }

    static ExtDefinitionView view(ExtDefinitionRow r) {
        return new ExtDefinitionView(
                r.code,
                r.ownerType,
                r.ownerId == null ? 0 : r.ownerId,
                r.kind,
                r.valueType,
                readOr(r.enumValues, OPTIONS, List.of()),
                readOr(r.targets, SET, Set.of()),
                readOr(r.writableBy, SET, Set.of()),
                Integer.valueOf(1).equals(r.buyerVisible),
                Integer.valueOf(1).equals(r.sellerVisible),
                readOr(r.propagate, LIST, List.of()),
                readOr(r.capabilities, CAPS, Map.of()),
                Integer.valueOf(1).equals(r.requiredOnPurchase),
                r.maxLength,
                r.status,
                r.version == null ? 0 : r.version,
                readOr(r.pendingCapabilities, CAPS, null),
                r.pendingBy,
                r.createdBy == null ? 0 : r.createdBy,
                r.updatedAt == null ? null : r.updatedAt.toInstant(ZoneOffset.UTC),
                r.audienceTag);
    }

    private static <T> T readOr(String json, TypeReference<T> type, T fallback) {
        return json == null || json.isBlank() ? fallback : JSON.readValue(json, type);
    }
}
