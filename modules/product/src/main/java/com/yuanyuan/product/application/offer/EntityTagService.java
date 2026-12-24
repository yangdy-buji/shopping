package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ExtDefinitionAdminApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.config.api.ExtValues;
import com.yuanyuan.events.product.EntityTagChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.product.api.OfferSellerApi.UpdateCapabilitiesCommand;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.offer.TagMaterializer;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.offer.EntityTagMapper;
import com.yuanyuan.product.infrastructure.offer.EntityTagRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import com.yuanyuan.product.infrastructure.offer.TagRuleMapper;
import com.yuanyuan.product.infrastructure.offer.TagRuleRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link EntityTagApi} 实现（专题“模型扩展与打标”，变更 iteration-5 #351–#353）。定义走不带缓存的读取：打标与重算要立刻看到刚通过复核的能力。
 * cap_flags 只由标签物化（#338 的勾选改写 plat.no_search / plat.hide_price，存量已由迁移回填为标签）。
 */
@Service
public class EntityTagService implements EntityTagApi {

    static final String NO_SEARCH = "plat.no_search";
    static final String HIDE_PRICE = "plat.hide_price";
    private static final int BATCH_LIMIT = 500;
    private static final int RULE_PAGE = 500;

    private final EntityTagMapper tags;
    private final TagRuleMapper rules;
    private final OfferMapper offers;
    private final ProductMapper products;
    private final CategoryMapper categories;
    private final OfferShelfService shelf;
    private final ExtDefinitionAdminApi defs;
    private final ProductSupport support;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;

    EntityTagService(
            EntityTagMapper tags,
            TagRuleMapper rules,
            OfferMapper offers,
            ProductMapper products,
            CategoryMapper categories,
            OfferShelfService shelf,
            ExtDefinitionAdminApi defs,
            ProductSupport support,
            ApplicationEventPublisher events,
            PlatformTransactionManager txm) {
        this.tags = tags;
        this.rules = rules;
        this.offers = offers;
        this.products = products;
        this.categories = categories;
        this.shelf = shelf;
        this.defs = defs;
        this.support = support;
        this.events = events;
        this.tx = new TransactionTemplate(txm);
        this.newTx = new TransactionTemplate(txm);
        this.newTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    @Transactional
    public void tag(TagCommand cmd) {
        requireEntity(cmd.entityType(), cmd.entityId());
        write(cmd);
    }

    private boolean write(TagCommand cmd) {
        ExtDefinitionView def = definitions().get(cmd.code());
        if (def == null) {
            throw notAllowed("unknownCode");
        }
        if (!def.writable()) {
            throw notAllowed("notActive");
        }
        if (!def.appliesTo(cmd.entityType())) {
            throw notAllowed("target");
        }
        String writer = "OPS".equals(cmd.source()) ? "OPS" : "SYSTEM";
        if (!def.writableBy(writer)) {
            throw notAllowed("writer");
        }
        String value = ExtValues.normalize(def, cmd.value());
        EntityTagRow existing = find(cmd.entityType(), cmd.entityId(), cmd.code());
        if (existing == null
                && tags.selectCount(new QueryWrapper<EntityTagRow>()
                                .eq("entity_type", cmd.entityType())
                                .eq("entity_id", cmd.entityId()))
                        >= ExtValues.MAX_PER_ENTITY) {
            throw new BizException(ProductError.PRODUCT_TAG_LIMIT);
        }
        LocalDateTime expire = cmd.expireAt() == null ? null : LocalDateTime.ofInstant(cmd.expireAt(), ZoneOffset.UTC);
        if (expire != null && !cmd.expireAt().isAfter(support.instant())) {
            throw notAllowed("expired");
        }
        if (existing != null
                && Objects.equals(existing.value, value)
                && Objects.equals(existing.expireAt, expire)
                && Objects.equals(existing.source, cmd.source())) {
            return false;
        }
        LocalDateTime now = support.now();
        EntityTagRow r = new EntityTagRow();
        r.id = support.nextId();
        r.entityType = cmd.entityType();
        r.entityId = cmd.entityId();
        r.tagCode = cmd.code();
        r.value = value;
        r.source = cmd.source();
        r.sourceRef = cmd.sourceRef() == null ? "" : cmd.sourceRef();
        r.effectiveFrom = now;
        r.expireAt = expire;
        r.createdBy = cmd.operatorId();
        r.createdAt = now;
        r.updatedAt = now;
        tags.upsert(r);
        rematerialize(cmd.entityType(), cmd.entityId());
        publish(cmd.entityType(), cmd.entityId(), cmd.code(), value, "TAG");
        return true;
    }

    @Override
    @Transactional
    public void untag(UntagCommand cmd) {
        remove(cmd.entityType(), cmd.entityId(), cmd.code(), "UNTAG");
    }

    private boolean remove(String entityType, long entityId, String code, String op) {
        int n = tags.delete(new QueryWrapper<EntityTagRow>()
                .eq("entity_type", entityType)
                .eq("entity_id", entityId)
                .eq("tag_code", code));
        if (n == 0) {
            return false;
        }
        rematerialize(entityType, entityId);
        publish(entityType, entityId, code, "", op);
        return true;
    }

    @Override
    public BatchTagResult batchTag(BatchTagCommand cmd) {
        if (cmd.entityIds() == null
                || cmd.entityIds().isEmpty()
                || cmd.entityIds().size() > BATCH_LIMIT) {
            throw notAllowed("batchSize");
        }
        Map<Long, String> failures = new LinkedHashMap<>();
        int ok = 0;
        for (Long id : new HashSet<>(cmd.entityIds())) {
            try {
                newTx.executeWithoutResult(s -> {
                    requireEntity(cmd.entityType(), id);
                    write(new TagCommand(
                            cmd.entityType(),
                            id,
                            cmd.code(),
                            cmd.value(),
                            "OPS",
                            cmd.batchNo(),
                            cmd.expireAt(),
                            cmd.operatorId()));
                });
                ok++;
            } catch (BizException e) {
                failures.put(id, e.errorCode().code());
            }
        }
        return new BatchTagResult(cmd.batchNo(), ok, failures.size(), failures);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TagView> listTags(String entityType, long entityId) {
        return tags
                .selectList(new QueryWrapper<EntityTagRow>()
                        .eq("entity_type", entityType)
                        .eq("entity_id", entityId)
                        .orderByAsc("tag_code"))
                .stream()
                .map(EntityTagService::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<TagView> search(String code, String entityType, PageQuery page) {
        QueryWrapper<EntityTagRow> w = new QueryWrapper<>();
        if (code != null && !code.isBlank()) {
            w.eq("tag_code", code);
        }
        if (entityType != null && !entityType.isBlank()) {
            w.eq("entity_type", entityType);
        }
        long total = tags.selectCount(w);
        w.orderByDesc("updated_at", "id").last("LIMIT " + page.size() + " OFFSET " + page.offset());
        return PageResult.of(
                tags.selectList(w).stream().map(EntityTagService::view).toList(), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public long countByCode(String code) {
        return tags.selectCount(new QueryWrapper<EntityTagRow>().eq("tag_code", code));
    }

    @Override
    @Transactional
    public void saveAttrOptions(long offerId, List<AttrOptionInput> options, long operatorId) {
        OfferRow o = offers.selectById(offerId);
        if (o == null) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        Map<String, ExtDefinitionView> all = definitions();
        List<AttrOptionInput> clean = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AttrOptionInput in : options == null ? List.<AttrOptionInput>of() : options) {
            ExtDefinitionView d = all.get(in.code());
            if (d == null || !d.writable() || !"ATTRIBUTE".equals(d.kind())) {
                throw notAllowed("unknownCode");
            }
            if (!d.appliesTo(OFFER) || !d.appliesTo("CART_ITEM") || !d.writableBy("BUYER")) {
                throw notAllowed("target");
            }
            if (!seen.add(in.code())) {
                throw notAllowed("duplicate");
            }
            List<String> values =
                    in.values() == null ? List.of() : List.copyOf(new java.util.LinkedHashSet<>(in.values()));
            if (values.isEmpty()) {
                throw notAllowed("noValues");
            }
            values.forEach(v -> ExtValues.normalize(d, v));
            clean.add(new AttrOptionInput(in.code(), values, in.required() || d.requiredOnPurchase()));
        }
        String json = clean.isEmpty() ? null : support.write(clean);
        shelf.update(o, w -> w.set("ext_attrs", json));
        shelf.emit(o, OfferChangeType.EDITED, Set.of("extAttrs"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TagRuleView> listRules() {
        return rules.selectList(new QueryWrapper<TagRuleRow>().orderByDesc("updated_at")).stream()
                .map(this::ruleView)
                .toList();
    }

    @Override
    @Transactional
    public long saveRule(SaveTagRuleCommand cmd) {
        ExtDefinitionView def = definitions().get(cmd.code());
        if (def == null || !def.writable()) {
            throw notAllowed("unknownCode");
        }
        if (!def.appliesTo(PRODUCT)) {
            throw notAllowed("target");
        }
        if (!def.writableBy("SYSTEM")) {
            throw notAllowed("writer");
        }
        String value = ExtValues.normalize(def, cmd.value());
        TagRuleCondition c = cmd.condition();
        if (c == null || (isEmpty(c.categoryIds()) && isEmpty(c.brandIds()) && isEmpty(c.compliance()))) {
            throw notAllowed("emptyRule");
        }
        LocalDateTime now = support.now();
        if (cmd.ruleId() == null) {
            TagRuleRow r = new TagRuleRow();
            r.id = support.nextId();
            r.tagCode = cmd.code();
            r.value = value;
            r.conditionJson = support.write(c);
            r.enabled = cmd.enabled();
            r.version = 0;
            r.createdBy = cmd.operatorId();
            r.createdAt = now;
            r.updatedAt = now;
            rules.insert(r);
            return r.id;
        }
        int n = rules.update(
                null,
                new UpdateWrapper<TagRuleRow>()
                        .eq("id", cmd.ruleId())
                        .eq("version", cmd.expectedVersion() == null ? -1 : cmd.expectedVersion())
                        .set("tag_code", cmd.code())
                        .set("value", value)
                        .set("condition_json", support.write(c))
                        .set("enabled", cmd.enabled())
                        .set("version", (cmd.expectedVersion() == null ? 0 : cmd.expectedVersion()) + 1)
                        .set("updated_at", now));
        if (n == 0) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        return cmd.ruleId();
    }

    /**
     * 定时全量：每条规则扫全部产品，命中打 RULE 标（运营已手工打的同 code 不覆盖），不再命中或规则停用的撤掉该规则打的标。逐实例独立事务，单个失败不影响其他。
     */
    @Override
    public int applyRules() {
        List<TagRuleRow> all = rules.selectList(null);
        int changed = 0;
        for (TagRuleRow rule : all) {
            String ref = String.valueOf(rule.id);
            Set<Long> matched = new HashSet<>();
            if (Boolean.TRUE.equals(rule.enabled)) {
                matched = matchedProducts(support.read(rule.conditionJson, TagRuleCondition.class));
            }
            Set<Long> current = tags
                    .selectList(new QueryWrapper<EntityTagRow>()
                            .eq("entity_type", PRODUCT)
                            .eq("source", "RULE")
                            .eq("source_ref", ref))
                    .stream()
                    .map(t -> t.entityId)
                    .collect(Collectors.toSet());
            for (Long id : matched) {
                changed += applyRule(rule, ref, id, true, current.contains(id)) ? 1 : 0;
            }
            for (Long id : current) {
                if (!matched.contains(id)) {
                    changed += applyRule(rule, ref, id, false, true) ? 1 : 0;
                }
            }
        }
        return changed;
    }

    /**
     * 一个产品的增量打标（商品事件，变更 iteration-5 #489）：判定与全量相同，全量任务保留做兜底。返回变更的实例数。
     * 只看产品自身的类目、品牌、合规属性；打标写的是 OfferChanged，不会再触发这里。
     */
    int applyRulesFor(long productId) {
        ProductRow p = products.selectById(productId);
        if (p == null) {
            return 0;
        }
        CategoryRow category = categories.selectById(p.categoryId);
        String path = category == null ? null : category.path;
        Compliance compliance = support.read(p.compliance, Compliance.class);
        int changed = 0;
        for (TagRuleRow rule : rules.selectList(null)) {
            String ref = String.valueOf(rule.id);
            boolean matched = Boolean.TRUE.equals(rule.enabled)
                    && TagMaterializer.matches(
                            support.read(rule.conditionJson, TagRuleCondition.class), path, p.brandId, compliance);
            boolean current = tags.selectCount(new QueryWrapper<EntityTagRow>()
                            .eq("entity_type", PRODUCT)
                            .eq("entity_id", productId)
                            .eq("tag_code", rule.tagCode)
                            .eq("source", "RULE")
                            .eq("source_ref", ref))
                    > 0;
            changed += applyRule(rule, ref, productId, matched, current) ? 1 : 0;
        }
        return changed;
    }

    /** (规则, 产品) 的判定落地：命中且没有就打（运营手工打的同 code 不覆盖）；不再命中且是这条规则打的就撤。全量与增量共用。 */
    private boolean applyRule(TagRuleRow rule, String ref, long productId, boolean matched, boolean current) {
        if (matched == current) {
            return false;
        }
        Boolean did = newTx.execute(s -> {
            if (matched) {
                return find(PRODUCT, productId, rule.tagCode) == null
                        && write(new TagCommand(PRODUCT, productId, rule.tagCode, rule.value, "RULE", ref, null, 0L));
            }
            return remove(PRODUCT, productId, rule.tagCode, "UNTAG");
        });
        return Boolean.TRUE.equals(did);
    }

    private Set<Long> matchedProducts(TagRuleCondition c) {
        Set<Long> out = new HashSet<>();
        long lastId = 0;
        Map<Long, String> paths = new LinkedHashMap<>();
        for (CategoryRow r : categories.selectList(null)) {
            paths.put(r.id, r.path);
        }
        while (true) {
            List<ProductRow> page = products.selectList(new QueryWrapper<ProductRow>()
                    .eq("deleted_id", 0)
                    .gt("id", lastId)
                    .orderByAsc("id")
                    .last("LIMIT " + RULE_PAGE));
            for (ProductRow p : page) {
                if (TagMaterializer.matches(
                        c, paths.get(p.categoryId), p.brandId, support.read(p.compliance, Compliance.class))) {
                    out.add(p.id);
                }
                lastId = p.id;
            }
            if (page.size() < RULE_PAGE) {
                return out;
            }
        }
    }

    /** 到期清理（定时任务）：删实例、重算物化、发 EXPIRE。返回清理数。 */
    int expireDue(int limit) {
        List<EntityTagRow> due = tags.selectList(new QueryWrapper<EntityTagRow>()
                .le("expire_at", support.now())
                .orderByAsc("expire_at")
                .last("LIMIT " + limit));
        int n = 0;
        for (EntityTagRow r : due) {
            Boolean did = tx.execute(s -> remove(r.entityType, r.entityId, r.tagCode, "EXPIRE"));
            n += Boolean.TRUE.equals(did) ? 1 : 0;
        }
        return n;
    }

    /** 定义能力或状态变更：重算持有该标签的实体。 */
    void rematerializeHolders(String code) {
        for (EntityTagRow r : tags.selectList(new QueryWrapper<EntityTagRow>().eq("tag_code", code))) {
            tx.executeWithoutResult(s -> rematerialize(r.entityType, r.entityId));
        }
    }

    /** #338 的不可搜索、隐藏价格勾选：写标签，不再直接改位。 */
    int updateCapabilities(long sellerId, UpdateCapabilitiesCommand cmd) {
        OfferRow o = offers.selectById(cmd.offerId());
        if (o == null || o.sellerId != sellerId) {
            throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
        }
        if (o.version != cmd.expectedVersion()) {
            throw new BizException(ProductError.PRODUCT_VERSION_CONFLICT);
        }
        set(o.id, NO_SEARCH, cmd.notSearchable());
        set(o.id, HIDE_PRICE, cmd.priceHidden());
        return offers.selectById(o.id).version;
    }

    private void set(long offerId, String code, boolean on) {
        if (on) {
            write(new TagCommand(OFFER, offerId, code, "", "OPS", "offer-capability", null, 0L));
        } else {
            remove(OFFER, offerId, code, "UNTAG");
        }
    }

    /**
     * 物化前锁定读 offer：普通读在可重复读下取的是事务快照，若标签增量规则、合规巡检等异步监听在此期间改过 offer
     * （version 已变），按旧版本条件更新会误报 PRODUCT_VERSION_CONFLICT，让运营的撤标 / 打标失败（门禁偶发）。
     * 锁定读拿到最新版本并挡住并发写；物化只覆盖 tags 与 cap_flags，以最新行为准即可。
     */
    private static final String LOCK_LATEST = "FOR UPDATE";

    private void rematerialize(String entityType, long entityId) {
        Map<String, ExtDefinitionView> all = definitions();
        if (PRODUCT.equals(entityType)) {
            Map<String, String> productTags = effective(PRODUCT, entityId, all);
            products.update(
                    null,
                    new UpdateWrapper<ProductRow>()
                            .eq("id", entityId)
                            .set("tags", productTags.isEmpty() ? null : support.write(productTags))
                            .set("updated_at", support.now()));
            for (OfferRow o : offers.selectList(new QueryWrapper<OfferRow>()
                    .eq("product_id", entityId)
                    .orderByAsc("id")
                    .last(LOCK_LATEST))) {
                materializeOffer(o, productTags, all);
            }
        } else {
            OfferRow o = offers.selectOne(
                    new QueryWrapper<OfferRow>().eq("id", entityId).last(LOCK_LATEST));
            if (o != null) {
                Map<String, String> productTags = o.productId == null ? Map.of() : effective(PRODUCT, o.productId, all);
                materializeOffer(o, productTags, all);
            }
        }
    }

    private void materializeOffer(OfferRow o, Map<String, String> productTags, Map<String, ExtDefinitionView> all) {
        Map<String, String> offerTags = effective(OFFER, o.id, all);
        long flags = TagMaterializer.capFlags(offerTags, productTags, all);
        String json = offerTags.isEmpty() ? null : support.write(offerTags);
        // 走到这里说明实例变了；产品标变更时 offer 自身不变，但快照里的合并标签变了，也要通知下游（搜索、购物车）
        shelf.update(o, w -> w.set("tags", json).set("cap_flags", flags));
        o.tags = json;
        o.capFlags = flags;
        shelf.emit(o, OfferChangeType.EDITED, Set.of("tags", "capFlags"));
    }

    private Map<String, String> effective(String entityType, long entityId, Map<String, ExtDefinitionView> all) {
        List<TagMaterializer.Instance> instances = tags
                .selectList(new QueryWrapper<EntityTagRow>()
                        .eq("entity_type", entityType)
                        .eq("entity_id", entityId))
                .stream()
                .map(t -> new TagMaterializer.Instance(t.tagCode, t.value, ProductSupport.instant(t.expireAt)))
                .toList();
        return TagMaterializer.effective(instances, all, support.instant());
    }

    private Map<String, ExtDefinitionView> definitions() {
        return defs.list(null).stream().collect(Collectors.toMap(ExtDefinitionView::code, Function.identity()));
    }

    private EntityTagRow find(String entityType, long entityId, String code) {
        return tags.selectOne(new QueryWrapper<EntityTagRow>()
                .eq("entity_type", entityType)
                .eq("entity_id", entityId)
                .eq("tag_code", code));
    }

    private void requireEntity(String entityType, long entityId) {
        if (PRODUCT.equals(entityType)) {
            if (products.selectById(entityId) == null) {
                throw new BizException(ProductError.PRODUCT_NOT_FOUND);
            }
        } else if (OFFER.equals(entityType)) {
            if (offers.selectById(entityId) == null) {
                throw new BizException(ProductError.PRODUCT_OFFER_NOT_FOUND);
            }
        } else {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.tagEntityType"));
        }
    }

    private void publish(String entityType, long entityId, String code, String value, String op) {
        Instant at = support.instant();
        events.publishEvent(new EntityTagChanged(
                DomainEvent.newEventId(),
                entityType + ":" + entityId,
                at,
                entityType,
                String.valueOf(entityId),
                code,
                value,
                op,
                BizCoded.NONE));
    }

    private TagRuleView ruleView(TagRuleRow r) {
        return new TagRuleView(
                r.id,
                r.tagCode,
                r.value,
                support.read(r.conditionJson, TagRuleCondition.class),
                Boolean.TRUE.equals(r.enabled),
                r.version == null ? 0 : r.version);
    }

    private static TagView view(EntityTagRow t) {
        return new TagView(
                t.entityType,
                t.entityId,
                t.tagCode,
                t.value,
                t.source,
                t.sourceRef,
                ProductSupport.instant(t.expireAt),
                t.createdBy == null ? 0 : t.createdBy,
                ProductSupport.instant(t.updatedAt));
    }

    private static boolean isEmpty(List<?> l) {
        return l == null || l.isEmpty();
    }

    private static BizException notAllowed(String variant) {
        return new BizException(
                ProductError.PRODUCT_TAG_NOT_ALLOWED,
                MessageText.variant(ProductError.PRODUCT_TAG_NOT_ALLOWED, variant));
    }
}
