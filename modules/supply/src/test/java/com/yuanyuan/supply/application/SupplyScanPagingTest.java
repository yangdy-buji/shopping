package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.supply.infrastructure.CancelRequestRepository;
import com.yuanyuan.supply.infrastructure.CancelRequestRepository.CancelRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderQueries;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

/** 取消请求与采购单对账按 id 游标扫完，不再只看队头一批（全局 review，变更 iteration-5 #860）。 */
class SupplyScanPagingTest {

    PurchaseOrderRepository pos = mock(PurchaseOrderRepository.class);
    PurchaseOrderQueries poQueries = mock(PurchaseOrderQueries.class);
    CancelRequestRepository cancelRequests = mock(CancelRequestRepository.class);
    SupplySettings settings = mock(SupplySettings.class);

    static CancelRow cancel(long id) {
        return new CancelRow(id, 1L, "CR" + id, "PO" + id, "D" + id, "[]", "PENDING", null, 0);
    }

    @Test
    void cancelRequestsBeyondTheFirstPageAreProcessed() {
        when(settings.enabled()).thenReturn(true);
        List<CancelRow> first = new ArrayList<>();
        for (long i = 1; i <= CancelProcessor.CANCEL_PAGE; i++) {
            first.add(cancel(i));
        }
        when(cancelRequests.pendingCancels(0L, CancelProcessor.CANCEL_PAGE)).thenReturn(first);
        when(cancelRequests.pendingCancels(CancelProcessor.CANCEL_PAGE, CancelProcessor.CANCEL_PAGE))
                .thenReturn(List.of(cancel(999)));
        when(pos.findPo(anyString())).thenReturn(Optional.empty());
        CancelProcessor processor = new CancelProcessor(
                pos,
                cancelRequests,
                mock(PurchaseOrderWriter.class),
                mock(SupplierCalls.class),
                mock(SupplyExceptions.class),
                settings,
                mock(ApplicationEventPublisher.class),
                Clock.systemUTC(),
                mock(PlatformTransactionManager.class));

        assertThat(processor.runDue()).isEqualTo(CancelProcessor.CANCEL_PAGE + 1);
        verify(pos).findPo("PO999");
    }

    @Test
    void reconciliationScansEveryOpenPurchaseOrderPage() {
        when(settings.enabled()).thenReturn(true);
        List<PoRow> first = new ArrayList<>();
        for (long i = 1; i <= PoReconciler.SCAN_PAGE; i++) {
            PoRow p = mock(PoRow.class);
            when(p.id()).thenReturn(i);
            first.add(p); // 没有供应商订单号的不对账，只推进游标
        }
        when(poQueries.openAfterAcceptance(anyLong(), anyInt()))
                .thenAnswer(inv -> (long) inv.getArgument(0) == 0L ? first : List.of());
        PoReconciler reconciler = new PoReconciler(
                pos,
                poQueries,
                mock(PurchaseOrderWriter.class),
                mock(ShipmentRecorder.class),
                mock(SupplierEventHandler.class),
                mock(SupplyExceptions.class),
                mock(SupplierCalls.class),
                settings,
                Clock.systemUTC(),
                mock(PlatformTransactionManager.class));

        assertThat(reconciler.runDue()).isZero();
        verify(poQueries).openAfterAcceptance(PoReconciler.SCAN_PAGE, PoReconciler.SCAN_PAGE);
    }
}
