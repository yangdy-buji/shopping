package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SaveRuleChainCommand;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand;
import com.yuanyuan.inventory.api.WarehouseAdminApi.ServiceAreaDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.ServiceCapabilityDto;
import com.yuanyuan.inventory.api.WarehouseAdminApi.SourcingRuleView;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.time.Clock;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 仓库维护与规则链的参数校验：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。
 * 英文与迁移前写死的文案逐字一致。
 */
class WarehouseAdminMessagesTest {

    private static final AddressDto ADDRESS = new AddressDto("1 Main St", null, "Oakland", "CA", "94607", "US");

    private final WarehouseMapper warehouses = mock(WarehouseMapper.class);
    private final WarehouseAdminService service = new WarehouseAdminService(
            warehouses,
            mock(SourcingMapper.class),
            mock(SourcingEngine.class),
            mock(SourcingSimulator.class),
            mock(StockMapper.class),
            mock(ApplicationEventPublisher.class),
            mock(IdGenerator.class),
            Clock.systemUTC(),
            mock(com.yuanyuan.common.config.FeatureFlags.class));

    private static SaveWarehouseCommand cmd(
            String code,
            String name,
            String type,
            String operatorType,
            AddressDto address,
            String timezone,
            LocalTime cutoff,
            Set<String> caps,
            boolean isDefault) {
        return new SaveWarehouseCommand(
                1L, code, name, type, operatorType, address, timezone, cutoff, 2, caps, 0, isDefault, 9L);
    }

    private static SaveWarehouseCommand valid() {
        return cmd(
                "OAK2",
                "Oakland",
                "SELF_OPERATED",
                "PLATFORM",
                ADDRESS,
                "America/Los_Angeles",
                LocalTime.NOON,
                Set.of(),
                false);
    }

    private static void expect(ThrowingCallable call, String code, String key, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.messageKey()).isEqualTo(key);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    private static final String INVALID = "COMMON_INVALID_ARGUMENT";

    @Test
    void warehouseFieldValidation() {
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", " ", "SELF_OPERATED", null, ADDRESS, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseNameRequired",
                "name is required.");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "X", null, ADDRESS, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseType",
                "Invalid warehouse type.");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "SELF_OPERATED", "X", ADDRESS, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.operatorType",
                "operatorType must be PLATFORM or SELLER.");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "SELF_OPERATED", null, null, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseAddress",
                "A valid US address is required.");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "SELF_OPERATED", null, ADDRESS, "Mars/Base", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.timezone",
                "Invalid timezone.");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "SELF_OPERATED", null, ADDRESS, "UTC", null, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.cutoffRequired",
                "cutoffTime and handlingDays are required.");
        expect(
                () -> service.createWarehouse(cmd(
                        "OAK2", "n", "SELF_OPERATED", null, ADDRESS, "UTC", LocalTime.NOON, Set.of("LASER"), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.unknownCapability",
                "Unknown capability: LASER");
        AddressDto canada = new AddressDto("1 Main St", null, "Oakland", "CA", "94607", "CA");
        expect(
                () -> service.createWarehouse(
                        cmd("OAK2", "n", "SELF_OPERATED", null, canada, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseCountry",
                "Only US warehouses are supported.");
        expect(
                () -> service.createWarehouse(
                        cmd("?", "n", "SELF_OPERATED", null, ADDRESS, "UTC", LocalTime.NOON, Set.of(), false)),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseCode",
                "Invalid warehouse code.");
    }

    @Test
    void updateAndStatus() {
        WarehouseRow current = new WarehouseRow();
        current.id = 7L;
        current.sellerId = 1L;
        current.code = "OAK1";
        current.status = "SUSPENDED";
        current.operatorType = "PLATFORM";
        current.isDefault = false;
        current.version = 1;
        when(warehouses.selectById(7L)).thenReturn(current);
        expect(
                () -> service.updateWarehouse(7L, valid(), 1),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseCodeImmutable",
                "Warehouse code cannot be changed.");
        SaveWarehouseCommand makeDefault =
                cmd("OAK1", "Oakland", "SELF_OPERATED", "PLATFORM", ADDRESS, "UTC", LocalTime.NOON, Set.of(), true);
        expect(
                () -> service.updateWarehouse(7L, makeDefault, 1),
                "INV_WAREHOUSE_DEFAULT_REQUIRED",
                "INV_WAREHOUSE_DEFAULT_REQUIRED.inactive",
                "A default warehouse must be active.");
        expect(
                () -> service.changeStatus(1L, 7L, "GONE", 9L),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.warehouseStatus",
                "status must be ACTIVE, SUSPENDED or CLOSED.");
    }

    @Test
    void serviceAreasAndCapabilities() {
        WarehouseRow current = new WarehouseRow();
        current.id = 7L;
        current.sellerId = 1L;
        when(warehouses.selectById(7L)).thenReturn(current);
        expect(
                () -> service.replaceServiceAreas(
                        1L,
                        7L,
                        List.of(new ServiceAreaDto("STATE", "ca", false), new ServiceAreaDto("STATE", "CA", false)),
                        9L),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.duplicateArea",
                "Duplicate area: CA");
        expect(
                () -> service.replaceServiceCapabilities(
                        1L, 7L, List.of(new ServiceCapabilityDto("x", 1L, List.of(), true)), 9L),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.serviceType",
                "Invalid serviceType.");
        expect(
                () -> service.replaceServiceCapabilities(
                        1L,
                        7L,
                        List.of(
                                new ServiceCapabilityDto("INSTALL", 1L, List.of(), true),
                                new ServiceCapabilityDto("INSTALL", 1L, List.of(), true)),
                        9L),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.duplicateCapability",
                "Duplicate service capability.");
        // 原文案为字符串拼接：null 渲染为 "null"
        expect(
                () -> service.replaceServiceCapabilities(
                        1L, 7L, List.of(new ServiceCapabilityDto("INSTALL", 1L, Arrays.asList("946", null), true)), 9L),
                INVALID,
                "COMMON_INVALID_ARGUMENT.inventory.zipPrefix",
                "Invalid zip prefix: null");
    }

    @Test
    void ruleChain() {
        SourcingRuleView zone = new SourcingRuleView("NEAREST_ZONE", 1, true, Map.of());
        expect(
                () -> service.saveRuleChain(new SaveRuleChainCommand(1L, List.of(), 2, false, 0, 9L)),
                "INV_RULE_CHAIN_INVALID",
                "INV_RULE_CHAIN_INVALID.rulesRequired",
                "At least one rule is required.");
        expect(
                () -> service.saveRuleChain(new SaveRuleChainCommand(1L, List.of(zone), 4, false, 0, 9L)),
                "INV_RULE_CHAIN_INVALID",
                "INV_RULE_CHAIN_INVALID.maxPackages",
                "maxPackages must be between 1 and 3.");
        expect(
                () -> service.saveRuleChain(new SaveRuleChainCommand(1L, List.of(zone, zone), 2, false, 0, 9L)),
                "INV_RULE_CHAIN_INVALID",
                "INV_RULE_CHAIN_INVALID.duplicateRule",
                "Duplicate rule: NEAREST_ZONE");
        SourcingRuleView badTolerance = new SourcingRuleView("NEAREST_ZONE", 1, true, Map.of("zoneTolerance", 9));
        expect(
                () -> service.saveRuleChain(new SaveRuleChainCommand(1L, List.of(badTolerance), 2, false, 0, 9L)),
                "INV_RULE_CHAIN_INVALID",
                "INV_RULE_CHAIN_INVALID.zoneTolerance",
                "zoneTolerance must be 0–8.");
        SourcingRuleView unknown = new SourcingRuleView(null, 1, true, Map.of());
        expect(
                () -> service.saveRuleChain(new SaveRuleChainCommand(1L, List.of(unknown), 2, false, 0, 9L)),
                "INV_RULE_CHAIN_INVALID",
                "INV_RULE_CHAIN_INVALID.unknownRule",
                "Unknown sourcing rule: null");
    }
}
