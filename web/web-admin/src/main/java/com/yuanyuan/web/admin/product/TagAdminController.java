package com.yuanyuan.web.admin.product;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ExtDefinitionAdminApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.UserTagApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 标签与扩展属性（管理后台 #22，专题“模型扩展与打标”，变更 iteration-5 #350–#357）：定义（ext:definition，能力变更双人复核）、
 * 实例打标与批量打标（ext:tag，商品走商品模块、会员走用户模块、订单走交易模块）、规则打标（ext:definition）。写操作与审计同一事务。
 */
@Tag(name = "admin-tags")
@RestController
@RequestMapping("/api/admin/v1/tags")
class TagAdminController {

    private final ExtDefinitionAdminApi definitions;
    private final EntityTagApi entityTags;
    private final OrderTagApi orderTags;
    private final UserTagApi userTags;
    private final ProductAdminSupport support;

    TagAdminController(
            ExtDefinitionAdminApi definitions,
            EntityTagApi entityTags,
            OrderTagApi orderTags,
            UserTagApi userTags,
            ProductAdminSupport support) {
        this.userTags = userTags;
        this.definitions = definitions;
        this.entityTags = entityTags;
        this.orderTags = orderTags;
        this.support = support;
    }

    record TagDefinitionItem(
            String code,
            String kind,
            String valueType,
            List<TagEnumOption> enumValues,
            Set<String> targets,
            Set<String> writableBy,
            boolean buyerVisible,
            boolean sellerVisible,
            List<String> propagate,
            Map<String, Boolean> capabilities,
            boolean requiredOnPurchase,
            Integer maxLength,
            String status,
            int version,
            Map<String, Boolean> pendingCapabilities,
            String pendingBy,
            String createdBy,
            Instant updatedAt,
            String audienceTag) {
        static TagDefinitionItem of(ExtDefinitionView v) {
            return new TagDefinitionItem(
                    v.code(),
                    v.kind(),
                    v.valueType(),
                    v.enumValues() == null
                            ? List.of()
                            : v.enumValues().stream()
                                    .map(o -> new TagEnumOption(o.value(), o.label()))
                                    .toList(),
                    v.targets(),
                    v.writableBy(),
                    v.buyerVisible(),
                    v.sellerVisible(),
                    v.propagate(),
                    v.capabilities(),
                    v.requiredOnPurchase(),
                    v.maxLength(),
                    v.status(),
                    v.version(),
                    v.pendingCapabilities(),
                    v.pendingBy() == null ? null : String.valueOf(v.pendingBy()),
                    String.valueOf(v.createdBy()),
                    v.updatedAt(),
                    v.audienceTag());
        }
    }

    record TagEnumOption(String value, String label) {}

    record DefineTagRequest(
            @NotBlank String code,
            @NotBlank String kind,
            @NotBlank String valueType,
            List<TagEnumOption> enumValues,
            Set<String> targets,
            Set<String> writableBy,
            Boolean buyerVisible,
            Boolean sellerVisible,
            List<String> propagate,
            Map<String, Boolean> capabilities,
            Boolean requiredOnPurchase,
            Integer maxLength,
            String audienceTag) {}

    record TagVersionRequest(int expectedVersion) {}

    record ProposeCapabilitiesRequest(Map<String, Boolean> capabilities, int expectedVersion) {}

    @Operation(operationId = "listTagDefinitions", summary = "标签与扩展属性定义")
    @RequirePermission({Permissions.EXT_DEFINITION, Permissions.EXT_TAG})
    @GetMapping("/definitions")
    List<TagDefinitionItem> list(@RequestParam(required = false) String target) {
        return definitions.list(target).stream().map(TagDefinitionItem::of).toList();
    }

    @Operation(operationId = "defineTag", summary = "新建或修改草稿（只有 plat.*，先定义后使用）")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions")
    TagDefinitionItem define(@Valid @RequestBody DefineTagRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        String code = support.audited(
                http,
                "ext:definition:define",
                "EXT_DEFINITION",
                c -> c,
                Map.of(
                        "code",
                        r.code(),
                        "capabilities",
                        String.valueOf(r.capabilities()),
                        "audienceTag",
                        String.valueOf(r.audienceTag())),
                () -> definitions.define(new ExtDefinitionAdminApi.DefineCommand(
                        r.code(),
                        r.kind(),
                        r.valueType(),
                        r.enumValues() == null
                                ? null
                                : r.enumValues().stream()
                                        .map(o -> new ExtDefinitionView.EnumOption(o.value(), o.label()))
                                        .toList(),
                        r.targets(),
                        r.writableBy(),
                        Boolean.TRUE.equals(r.buyerVisible()),
                        !Boolean.FALSE.equals(r.sellerVisible()),
                        r.propagate(),
                        r.capabilities(),
                        Boolean.TRUE.equals(r.requiredOnPurchase()),
                        r.maxLength(),
                        op,
                        r.audienceTag())));
        return TagDefinitionItem.of(definitions.get(code));
    }

    @Operation(operationId = "activateTag", summary = "启用（带能力影响的定义，启用人须不同于最后修改草稿的人）")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/activate")
    TagDefinitionItem activate(@PathVariable String code, @RequestBody TagVersionRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        return write(http, "ext:definition:activate", code, () -> definitions.activate(code, r.expectedVersion(), op));
    }

    @Operation(operationId = "deprecateTag", summary = "废弃：停止新写入，存量仍生效")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/deprecate")
    TagDefinitionItem deprecate(@PathVariable String code, @RequestBody TagVersionRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        return write(
                http, "ext:definition:deprecate", code, () -> definitions.deprecate(code, r.expectedVersion(), op));
    }

    @Operation(operationId = "retireTag", summary = "退役：存量清完才能退役")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/retire")
    TagDefinitionItem retire(@PathVariable String code, @RequestBody TagVersionRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        if (entityTags.countByCode(code) + orderTags.countActiveByCode(code) + userTags.countByCode(code) > 0) {
            throw new BizException(
                    ConfigError.CONFIG_EXT_ILLEGAL_STATE,
                    MessageText.variant(ConfigError.CONFIG_EXT_ILLEGAL_STATE, "inUse"));
        }
        return write(http, "ext:definition:retire", code, () -> definitions.retire(code, r.expectedVersion(), op));
    }

    @Operation(operationId = "proposeTagCapabilities", summary = "提交能力变更（待另一人复核）")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/capabilities")
    TagDefinitionItem propose(
            @PathVariable String code, @RequestBody ProposeCapabilitiesRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        return write(
                http,
                "ext:definition:capabilities:propose",
                code,
                () -> definitions.proposeCapabilities(code, r.capabilities(), r.expectedVersion(), op));
    }

    @Operation(operationId = "approveTagCapabilities", summary = "复核通过能力变更（复核人须不同于提交人），持有该标签的商品随后重算")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/capabilities/approve")
    TagDefinitionItem approve(@PathVariable String code, @RequestBody TagVersionRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        return write(
                http,
                "ext:definition:capabilities:approve",
                code,
                () -> definitions.approveCapabilities(code, r.expectedVersion(), op));
    }

    @Operation(operationId = "rejectTagCapabilities", summary = "驳回能力变更")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/definitions/{code}/capabilities/reject")
    TagDefinitionItem rejectCapabilities(
            @PathVariable String code, @RequestBody TagVersionRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        return write(
                http,
                "ext:definition:capabilities:reject",
                code,
                () -> definitions.rejectCapabilities(code, r.expectedVersion(), op));
    }

    private TagDefinitionItem write(HttpServletRequest http, String action, String code, Runnable work) {
        support.audited(http, action, "EXT_DEFINITION", c -> code, Map.of("code", code), () -> {
            work.run();
            return code;
        });
        return TagDefinitionItem.of(definitions.get(code));
    }

    // ---------- 实例 ----------

    record EntityTagItem(
            String entityType,
            String entityId,
            String code,
            String value,
            String source,
            String sourceRef,
            String status,
            Instant expireAt,
            String createdBy,
            Instant updatedAt) {
        static EntityTagItem of(EntityTagApi.TagView t) {
            return new EntityTagItem(
                    t.entityType(),
                    String.valueOf(t.entityId()),
                    t.code(),
                    t.value(),
                    t.source(),
                    t.sourceRef(),
                    "ACTIVE",
                    t.expireAt(),
                    String.valueOf(t.createdBy()),
                    t.updatedAt());
        }

        static EntityTagItem of(UserTagApi.UserTagView t) {
            return new EntityTagItem(
                    ExtDefinitionView.USER,
                    String.valueOf(t.userId()),
                    t.code(),
                    t.value(),
                    t.source(),
                    t.sourceRef(),
                    "ACTIVE",
                    t.expireAt(),
                    String.valueOf(t.createdBy()),
                    t.updatedAt());
        }

        static EntityTagItem of(OrderTagApi.OrderTagView t) {
            return new EntityTagItem(
                    t.entityType(),
                    t.entityNo(),
                    t.code(),
                    t.value(),
                    t.source(),
                    t.sourceRef(),
                    t.status(),
                    null,
                    String.valueOf(t.createdBy()),
                    t.updatedAt());
        }
    }

    record EntityTagPage(List<EntityTagItem> items, long total, int page, int size) {}

    record ApplyTagRequest(@NotBlank String code, String value, Instant expireAt) {}

    record BatchTagRequest(
            @NotBlank String batchNo,
            @NotBlank String entityType,
            List<String> entityIds,
            @NotBlank String code,
            String value,
            Instant expireAt) {}

    record BatchTagFailure(String entityId, String code) {}

    record BatchTagResponse(String batchNo, int succeeded, int failed, List<BatchTagFailure> failures) {}

    @Operation(operationId = "searchEntityTags", summary = "按标签查实例（entityType = USER 查会员，其余查商品）")
    @RequirePermission(Permissions.EXT_TAG)
    @GetMapping("/instances")
    EntityTagPage instances(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String entityType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (ExtDefinitionView.USER.equals(entityType)) {
            PageResult<UserTagApi.UserTagView> u = userTags.search(code, new PageQuery(page, size));
            return new EntityTagPage(u.items().stream().map(EntityTagItem::of).toList(), u.total(), u.page(), u.size());
        }
        PageResult<EntityTagApi.TagView> r = entityTags.search(code, entityType, new PageQuery(page, size));
        return new EntityTagPage(r.items().stream().map(EntityTagItem::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(
            operationId = "listEntityTags",
            summary = "某实体的标签（PRODUCT / OFFER / USER / PARENT_ORDER / ORDER / ORDER_ITEM）")
    @RequirePermission(Permissions.EXT_TAG)
    @GetMapping("/entities/{entityType}/{entityId}")
    List<EntityTagItem> entity(@PathVariable String entityType, @PathVariable String entityId) {
        if (ExtDefinitionView.USER.equals(entityType)) {
            return userTags.list(longId(entityId)).stream()
                    .map(EntityTagItem::of)
                    .toList();
        }
        return isProduct(entityType)
                ? entityTags.listTags(entityType, longId(entityId)).stream()
                        .map(EntityTagItem::of)
                        .toList()
                : orderTags.list(entityType, entityId).stream()
                        .map(EntityTagItem::of)
                        .toList();
    }

    @Operation(operationId = "applyEntityTag", summary = "打标（后写覆盖前写）")
    @RequirePermission(Permissions.EXT_TAG)
    @PostMapping("/entities/{entityType}/{entityId}")
    List<EntityTagItem> apply(
            @PathVariable String entityType,
            @PathVariable String entityId,
            @Valid @RequestBody ApplyTagRequest r,
            HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "ext:tag:apply",
                entityType,
                c -> entityId,
                Map.of("code", r.code(), "value", r.value() == null ? "" : r.value()),
                () -> {
                    if (isProduct(entityType)) {
                        entityTags.tag(new EntityTagApi.TagCommand(
                                entityType, longId(entityId), r.code(), r.value(), "OPS", "", r.expireAt(), op));
                    } else if (ExtDefinitionView.USER.equals(entityType)) {
                        userTags.tag(
                                new UserTagApi.UserTagCommand(longId(entityId), r.code(), r.value(), r.expireAt(), op));
                    } else {
                        orderTags.tag(entityType, entityId, r.code(), r.value(), "OPS", "", op);
                    }
                    return entityId;
                });
        return entity(entityType, entityId);
    }

    @Operation(operationId = "removeEntityTag", summary = "撤标（订单标保留已撤销记录）")
    @RequirePermission(Permissions.EXT_TAG)
    @DeleteMapping("/entities/{entityType}/{entityId}/{code}")
    List<EntityTagItem> remove(
            @PathVariable String entityType,
            @PathVariable String entityId,
            @PathVariable String code,
            HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(http, "ext:tag:remove", entityType, c -> entityId, Map.of("code", code), () -> {
            if (isProduct(entityType)) {
                entityTags.untag(new EntityTagApi.UntagCommand(entityType, longId(entityId), code, op));
            } else if (ExtDefinitionView.USER.equals(entityType)) {
                userTags.untag(longId(entityId), code);
            } else {
                orderTags.untag(entityType, entityId, code, op);
            }
            return entityId;
        });
        return entity(entityType, entityId);
    }

    @Operation(operationId = "batchTagEntities", summary = "批量打标（商品侧，单个失败不影响其他，重复执行无副作用）")
    @RequirePermission(Permissions.EXT_TAG)
    @PostMapping("/batch")
    BatchTagResponse batch(@Valid @RequestBody BatchTagRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        List<Long> ids = (r.entityIds() == null ? List.<String>of() : r.entityIds())
                .stream().map(TagAdminController::longId).toList();
        // 逐个独立事务（批量里每个实体一个事务），审计只记一条汇总，放在批量之后
        EntityTagApi.BatchTagResult result = entityTags.batchTag(new EntityTagApi.BatchTagCommand(
                r.batchNo(), r.entityType(), ids, r.code(), r.value(), r.expireAt(), op));
        support.audited(
                http,
                "ext:tag:batch",
                r.entityType(),
                c -> r.batchNo(),
                Map.of(
                        "code", r.code(),
                        "succeeded", result.succeeded(),
                        "failed", result.failed()),
                () -> r.batchNo());
        return new BatchTagResponse(
                result.batchNo(),
                result.succeeded(),
                result.failed(),
                result.failures().entrySet().stream()
                        .map(e -> new BatchTagFailure(String.valueOf(e.getKey()), e.getValue()))
                        .toList());
    }

    record AttrOptionItem(@NotBlank String code, List<String> values, Boolean required) {}

    record SaveAttrOptionsRequest(List<AttrOptionItem> options) {}

    @Operation(operationId = "saveOfferAttrOptions", summary = "设置 offer 上买家可选属性及可选值（如礼品装箱单）")
    @RequirePermission(Permissions.EXT_TAG)
    @PutMapping("/offers/{offerId}/attr-options")
    void saveAttrOptions(@PathVariable String offerId, @RequestBody SaveAttrOptionsRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        List<EntityTagApi.AttrOptionInput> in = (r.options() == null ? List.<AttrOptionItem>of() : r.options())
                .stream()
                        .map(o -> new EntityTagApi.AttrOptionInput(
                                o.code(), o.values(), Boolean.TRUE.equals(o.required())))
                        .toList();
        support.audited(http, "ext:tag:attr-options", "OFFER", c -> offerId, Map.of("count", in.size()), () -> {
            entityTags.saveAttrOptions(longId(offerId), in, op);
            return offerId;
        });
    }

    // ---------- 规则 ----------

    record TagRuleCondition(List<String> categoryIds, List<String> brandIds, List<String> compliance) {
        EntityTagApi.TagRuleCondition toApi() {
            return new EntityTagApi.TagRuleCondition(longs(categoryIds), longs(brandIds), compliance);
        }

        static TagRuleCondition of(EntityTagApi.TagRuleCondition c) {
            return new TagRuleCondition(strings(c.categoryIds()), strings(c.brandIds()), c.compliance());
        }

        private static List<Long> longs(List<String> in) {
            return in == null
                    ? List.of()
                    : in.stream().map(TagAdminController::longId).toList();
        }

        private static List<String> strings(List<Long> in) {
            return in == null ? List.of() : in.stream().map(String::valueOf).toList();
        }
    }

    record TagRuleItem(
            String ruleId, String code, String value, TagRuleCondition condition, boolean enabled, int version) {
        static TagRuleItem of(EntityTagApi.TagRuleView r) {
            return new TagRuleItem(
                    String.valueOf(r.ruleId()),
                    r.code(),
                    r.value(),
                    TagRuleCondition.of(r.condition()),
                    r.enabled(),
                    r.version());
        }
    }

    record SaveTagRuleRequest(
            String ruleId,
            @NotBlank String code,
            String value,
            TagRuleCondition condition,
            Boolean enabled,
            Integer expectedVersion) {}

    record ApplyTagRulesResponse(int changed) {}

    @Operation(operationId = "listTagRules", summary = "打标规则")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @GetMapping("/rules")
    List<TagRuleItem> rules() {
        return entityTags.listRules().stream().map(TagRuleItem::of).toList();
    }

    @Operation(operationId = "saveTagRule", summary = "新建或修改打标规则（按类目、品牌、合规属性，打在产品上）")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/rules")
    List<TagRuleItem> saveRule(@Valid @RequestBody SaveTagRuleRequest r, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "ext:rule:save",
                "TAG_RULE",
                id -> id,
                Map.of("code", r.code(), "enabled", !Boolean.FALSE.equals(r.enabled())),
                () -> entityTags.saveRule(new EntityTagApi.SaveTagRuleCommand(
                        r.ruleId() == null || r.ruleId().isBlank() ? null : longId(r.ruleId()),
                        r.code(),
                        r.value(),
                        r.condition() == null ? null : r.condition().toApi(),
                        !Boolean.FALSE.equals(r.enabled()),
                        r.expectedVersion(),
                        op)));
        return rules();
    }

    @Operation(operationId = "applyTagRules", summary = "立即跑一次规则打标（定时任务每小时也跑）")
    @RequirePermission(Permissions.EXT_DEFINITION)
    @PostMapping("/rules/apply")
    ApplyTagRulesResponse applyRules(HttpServletRequest http) {
        int changed = entityTags.applyRules();
        support.audited(http, "ext:rule:apply", "TAG_RULE", c -> "all", Map.of("changed", changed), () -> changed);
        return new ApplyTagRulesResponse(changed);
    }

    private static boolean isProduct(String entityType) {
        return EntityTagApi.PRODUCT.equals(entityType) || EntityTagApi.OFFER.equals(entityType);
    }

    private static long longId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.tagEntityType"));
        }
    }
}
