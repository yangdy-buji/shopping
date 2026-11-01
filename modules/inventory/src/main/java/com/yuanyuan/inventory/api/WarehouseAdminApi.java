package com.yuanyuan.inventory.api;

import java.time.LocalTime;
import java.util.List;
import java.util.Set;

/**
 * 管理后台：仓库（由 web-admin 调用）。一期单仓只提供 listWarehouses；仓库维护、服务区域、选仓规则链、模拟与选仓日志
 * 随多仓（迭代 2）提供。
 */
public interface WarehouseAdminApi {

    List<WarehouseView> listWarehouses(long sellerId);

    record ServiceAreaDto(String areaType, String areaCode, boolean excluded) {}

    record AddressDto(String line1, String line2, String city, String state, String postalCode, String country) {}

    record WarehouseView(
            long id,
            String code,
            String name,
            String type,
            String operatorType,
            AddressDto address,
            String timezone,
            LocalTime cutoffTime,
            int handlingDays,
            Set<String> capabilities,
            List<ServiceAreaDto> serviceAreas,
            int priority,
            boolean isDefault,
            String status,
            int version) {}
}
