package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofExportView;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 买家凭证导出（review 2026-12-19 P-02）：按工单号一次查出凭证再分组，结果与逐个工单查一致。 */
class BuyerProofExportTest {

    final StoreFixture f = new StoreFixture();
    final ServiceWorkOrderMapper orders = mock(ServiceWorkOrderMapper.class);
    final WorkOrderProofMapper proofs = mock(WorkOrderProofMapper.class);
    final ServiceSlots slots = mock(ServiceSlots.class);
    final ServiceProofFiles files = mock(ServiceProofFiles.class);
    final WorkOrderStore workOrders = new WorkOrderStore(
            orders,
            mock(WorkOrderLogMapper.class),
            proofs,
            mock(ServiceTechnicianMapper.class),
            mock(FulfillmentItemMapper.class),
            slots,
            f.config,
            f.store);
    final WorkOrderViews views = new WorkOrderViews(workOrders, slots, f.store);
    final BuyerWorkOrderService service = new BuyerWorkOrderService(
            workOrders, views, mock(WorkOrderScheduling.class), mock(WorkOrderFieldSupport.class), files);

    static ServiceWorkOrderRow workOrder(String no) {
        ServiceWorkOrderRow r = new ServiceWorkOrderRow();
        r.workOrderNo = no;
        r.orderNo = "S-" + no;
        r.buyerId = 42L;
        return r;
    }

    static WorkOrderProofRow proof(long id, String workOrderNo, String type) {
        WorkOrderProofRow p = new WorkOrderProofRow();
        p.id = id;
        p.workOrderNo = workOrderNo;
        p.proofType = type;
        p.fileKey = "service-proof/" + workOrderNo + "/" + id + ".jpg";
        p.createdAt = LocalDateTime.of(2026, 11, 1, 10, 0).plusMinutes(id);
        return p;
    }

    /** 旧实现：每个工单查一次（按 id 升序），逐条输出；这里按同样的规则从全量凭证里算出期望结果。 */
    private List<ProofExportView> perWorkOrder(List<ServiceWorkOrderRow> rows, List<WorkOrderProofRow> all) {
        List<ProofExportView> out = new ArrayList<>();
        for (ServiceWorkOrderRow r : rows) {
            all.stream()
                    .filter(p -> p.workOrderNo.equals(r.workOrderNo))
                    .sorted((a, b) -> Long.compare(a.id, b.id))
                    .filter(p -> !"SERIAL_NO".equals(p.proofType))
                    .forEach(p -> out.add(new ProofExportView(
                            r.workOrderNo,
                            r.orderNo,
                            p.proofType,
                            "https://files/" + p.fileKey,
                            FulfillmentStore.instant(p.createdAt))));
        }
        return out;
    }

    @Test
    void oneQueryGroupedByWorkOrderMatchesThePerWorkOrderResult() {
        // 工单顺序不是工单号顺序，凭证 id 在工单之间交错；W3 没有凭证，W1 有一条不导出的序列号
        List<ServiceWorkOrderRow> rows = List.of(workOrder("W2"), workOrder("W1"), workOrder("W3"));
        List<WorkOrderProofRow> all = List.of(
                proof(1, "W1", "PHOTO_BEFORE"),
                proof(2, "W2", "PHOTO_AFTER"),
                proof(3, "W1", "SERIAL_NO"),
                proof(4, "W2", "SIGNATURE"),
                proof(5, "W1", "PHOTO_AFTER"));
        when(orders.selectList(any())).thenReturn(rows);
        when(proofs.selectList(any())).thenReturn(all);
        when(files.url(any())).thenAnswer(i -> "https://files/" + i.getArgument(0));

        List<ProofExportView> out = service.exportProofs(42L);

        assertThat(out).isEqualTo(perWorkOrder(rows, all));
        assertThat(out)
                .extracting(ProofExportView::workOrderNo, ProofExportView::proofType)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("W2", "PHOTO_AFTER"),
                        org.assertj.core.groups.Tuple.tuple("W2", "SIGNATURE"),
                        org.assertj.core.groups.Tuple.tuple("W1", "PHOTO_BEFORE"),
                        org.assertj.core.groups.Tuple.tuple("W1", "PHOTO_AFTER"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<WorkOrderProofRow>> query = ArgumentCaptor.forClass(Wrapper.class);
        verify(proofs, times(1)).selectList(query.capture());
        QueryWrapper<WorkOrderProofRow> q = (QueryWrapper<WorkOrderProofRow>) query.getValue();
        assertThat(q.getCustomSqlSegment()).contains("work_order_no IN").contains("ORDER BY id ASC");
        assertThat(q.getParamNameValuePairs().values()).containsExactlyInAnyOrder("W2", "W1", "W3");
    }

    @Test
    void noWorkOrdersMeansNoProofQuery() {
        when(orders.selectList(any())).thenReturn(List.of());

        assertThat(service.exportProofs(42L)).isEmpty();

        verify(proofs, never()).selectList(any());
    }
}
