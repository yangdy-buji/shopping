package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.AftersaleMiscMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReasonRow;
import com.yuanyuan.common.BizException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 原因配置（aftersale_reason），每次读库（表很小，管理后台改后即时生效）。 */
@Component
class ReasonCatalog {

    private final AftersaleMiscMapper misc;

    ReasonCatalog(AftersaleMiscMapper misc) {
        this.misc = misc;
    }

    Map<String, ReasonDef> all() {
        Map<String, ReasonDef> out = new LinkedHashMap<>();
        for (ReasonRow r : misc.reasons()) {
            if (Boolean.TRUE.equals(r.enabled)) {
                out.put(r.code, toDef(r));
            }
        }
        return out;
    }

    ReasonDef require(String code) {
        ReasonDef d = code == null ? null : all().get(code);
        if (d == null) {
            throw new BizException(AftersaleError.AFTERSALE_REASON_INVALID);
        }
        return d;
    }

    /** 买家可选、适用于给定类型与行类型的原因。 */
    List<ReasonDef> selectable(Set<AftersaleType> types, String itemType) {
        return all().values().stream()
                .filter(ReasonDef::buyerSelectable)
                // 虚拟商品原因只在服务券 / 凭证申请时展示（迭代 5 切片 5A）
                .filter(d -> !VirtualAftersale.VIRTUAL_REASONS.contains(d.code()))
                .filter(d -> d.itemTypes().contains(itemType))
                .filter(d -> d.types().stream().anyMatch(types::contains))
                .toList();
    }

    /** 虚拟商品可选原因（按履约类型）。 */
    List<ReasonDef> selectableVirtual(com.yuanyuan.common.model.FulfillmentType type) {
        Set<String> codes = VirtualAftersale.reasonsFor(type);
        return all().values().stream()
                .filter(ReasonDef::buyerSelectable)
                .filter(d -> codes.contains(d.code()))
                .toList();
    }

    static ReasonDef toDef(ReasonRow r) {
        Set<AftersaleType> types = EnumSet.noneOf(AftersaleType.class);
        for (String t : AftersaleSupport.readStrings(r.applicableTypes)) {
            types.add(AftersaleType.valueOf(t));
        }
        Set<String> itemTypes =
                AftersaleSupport.readStrings(r.applicableItemTypes).stream().collect(Collectors.toUnmodifiableSet());
        return new ReasonDef(
                r.code,
                r.name,
                Responsibility.valueOf(r.responsibility),
                Boolean.TRUE.equals(r.requireEvidence),
                types,
                itemTypes,
                Boolean.TRUE.equals(r.buyerSelectable));
    }
}
