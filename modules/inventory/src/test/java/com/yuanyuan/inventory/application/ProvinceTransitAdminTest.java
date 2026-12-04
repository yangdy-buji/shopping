package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

/** 仓到省份时效的后台维护（中国站 C4-2d2，变更 cn-#47；供选仓规则 NEAREST_PROVINCE，cn-#35）。 */
class ProvinceTransitAdminTest {

    private final WarehouseMapper warehouses = mock(WarehouseMapper.class);
    private final SourcingMapper sourcing = mock(SourcingMapper.class);
    private final WarehouseAdminService service = new WarehouseAdminService(
            warehouses,
            sourcing,
            mock(SourcingEngine.class),
            mock(SourcingSimulator.class),
            mock(StockMapper.class),
            mock(ApplicationEventPublisher.class),
            mock(IdGenerator.class),
            Clock.systemUTC(),
            mock(com.yuanyuan.common.config.FeatureFlags.class));

    @BeforeEach
    void warehouse() {
        WarehouseRow w = new WarehouseRow();
        w.id = 7L;
        w.sellerId = 1L;
        w.deleted = false;
        when(warehouses.selectById(7L)).thenReturn(w);
    }

    @Test
    void replaceDeletesThenInsertsEachProvince() {
        service.replaceProvinceTransit(
                1L, 7L, List.of(new ProvinceTransitDto("33", 1), new ProvinceTransitDto(" 54 ", 6)), 9L);

        InOrder order = inOrder(sourcing);
        order.verify(sourcing).deleteProvinceTransit(7L);
        order.verify(sourcing).insertProvinceTransit(eq(7L), eq("33"), eq(1), eq(9L), any());
        order.verify(sourcing).insertProvinceTransit(eq(7L), eq("54"), eq(6), eq(9L), any());
    }

    @Test
    void emptyListClearsTheTable() {
        service.replaceProvinceTransit(1L, 7L, List.of(), 9L);
        verify(sourcing).deleteProvinceTransit(7L);
        verify(sourcing, never()).insertProvinceTransit(anyLong(), anyString(), anyInt(), anyLong(), any());
    }

    @Test
    void listMapsRows() {
        SourcingMapper.ProvinceTransitItemRow r = new SourcingMapper.ProvinceTransitItemRow();
        r.provinceCode = "33";
        r.transitDays = 2;
        when(sourcing.provinceTransitOf(7L)).thenReturn(List.of(r));
        assertThat(service.listProvinceTransit(1L, 7L)).containsExactly(new ProvinceTransitDto("33", 2));
    }

    @Test
    void invalidRowsAreRejectedBeforeWriting() {
        expect(List.of(new ProvinceTransitDto("330106", 2)), "COMMON_INVALID_ARGUMENT.inventory.provinceCode");
        expect(List.of(new ProvinceTransitDto("CA", 2)), "COMMON_INVALID_ARGUMENT.inventory.provinceCode");
        expect(List.of(new ProvinceTransitDto("33", 0)), "COMMON_INVALID_ARGUMENT.inventory.transitDays");
        expect(List.of(new ProvinceTransitDto("33", 31)), "COMMON_INVALID_ARGUMENT.inventory.transitDays");
        expect(
                List.of(new ProvinceTransitDto("33", 1), new ProvinceTransitDto("33", 2)),
                "COMMON_INVALID_ARGUMENT.inventory.duplicateArea");
        verify(sourcing, never()).deleteProvinceTransit(anyLong());
    }

    @Test
    void otherSellersWarehouseIsNotFound() {
        assertThatThrownBy(() -> service.listProvinceTransit(2L, 7L))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(InventoryError.INV_WAREHOUSE_NOT_FOUND.code()));
    }

    private void expect(List<ProvinceTransitDto> rows, String key) {
        assertThatThrownBy(() -> service.replaceProvinceTransit(1L, 7L, rows, 9L))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.messageKey()).isEqualTo(key));
    }
}
