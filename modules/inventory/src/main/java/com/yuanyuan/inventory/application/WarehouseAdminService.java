package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 仓库只读列表（一期单仓；仓库维护与选仓规则链随迭代 2 多仓提供）。 */
@Service
class WarehouseAdminService implements WarehouseAdminApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WarehouseMapper warehouses;

    WarehouseAdminService(WarehouseMapper warehouses) {
        this.warehouses = warehouses;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WarehouseView> listWarehouses(long sellerId) {
        return warehouses
                .selectList(new QueryWrapper<WarehouseRow>()
                        .eq("seller_id", sellerId)
                        .eq("deleted", 0)
                        .orderByAsc("priority", "code"))
                .stream()
                .map(w -> new WarehouseView(
                        w.id,
                        w.code,
                        w.name,
                        w.type,
                        w.operatorType,
                        new AddressDto(w.addressLine1, w.addressLine2, w.city, w.state, w.postalCode, w.country),
                        w.timezone,
                        w.cutoffTime,
                        w.handlingDays == null ? 1 : w.handlingDays,
                        capabilities(w.capabilities),
                        warehouses.serviceAreas(w.id).stream()
                                .map(a -> new ServiceAreaDto(a.areaType, a.areaCode, Boolean.TRUE.equals(a.excluded)))
                                .toList(),
                        w.priority == null ? 100 : w.priority,
                        Boolean.TRUE.equals(w.isDefault),
                        w.status,
                        w.version == null ? 0 : w.version))
                .toList();
    }

    static Set<String> capabilities(String json) {
        Set<String> result = new LinkedHashSet<>();
        if (json == null || json.isBlank()) {
            return result;
        }
        for (JsonNode n : JSON.readTree(json)) {
            result.add(n.asString());
        }
        return result;
    }
}
