package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobItemsFailedException;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.user.api.LegalHoldApi;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 收件地址到期匿名化（变更 iteration-5 #331）：只留州与邮编，法律保留跳过，全部失败时不报成功。 */
class AddressRetentionJobTest {

    final StoreFixture f = new StoreFixture();
    final ServiceWorkOrderMapper orders = mock(ServiceWorkOrderMapper.class);
    final LegalHoldApi holds = mock(LegalHoldApi.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final AddressRetentionJob job = new AddressRetentionJob(f.store, orders, holds, new JobHeartbeat(registry));

    @BeforeEach
    void cipher() {
        when(f.cipher.encrypt(any())).thenAnswer(i -> i.getArgument(0));
        when(f.cipher.decrypt(any())).thenAnswer(i -> i.getArgument(0));
    }

    @AfterEach
    void close() {
        JobRound.close();
    }

    private static DeliveryOrderRow delivery(long id) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.id = id;
        d.deliveryNo = "D" + id;
        d.orderNo = "S" + id;
        d.receiverState = "CA";
        d.receiverZip = "94107";
        return d;
    }

    @Test
    void strippedSnapshotStillDecryptsAndKeepsOnlyStateAndZip() {
        byte[] enc = f.store.encrypt(AddressRetentionJob.stripped("CA", "94107"), null);
        String json = new String(enc, StandardCharsets.UTF_8);
        assertThat(json).doesNotContain("Main St");
        FulfillmentStore.Receiver r = f.store.decrypt(enc);
        PostalAddressDto a = r.address();
        assertThat(a.state()).isEqualTo("CA");
        assertThat(a.zip()).isEqualTo("94107");
        assertThat(a.name()).isEmpty();
        assertThat(a.street1()).isEmpty();
        assertThat(a.phone()).isEmpty();
        assertThat(r.email()).isNull();
    }

    @Test
    void legalHoldIsSkippedAndOthersAreUpdated() {
        when(f.deliveries.selectList(any())).thenReturn(List.of(delivery(1), delivery(2)));
        when(holds.isHeld(LegalHoldApi.SCOPE_ORDER, "S1")).thenReturn(true);
        when(f.deliveries.update(any(), any())).thenReturn(1);
        assertThat(job.anonymizeDeliveries(LocalDateTime.of(2024, 12, 1, 0, 0))).isEqualTo(1);
    }

    private static List<DeliveryOrderRow> deliveries(long fromId, int n) {
        List<DeliveryOrderRow> rows = new java.util.ArrayList<>();
        for (long id = fromId; id < fromId + n; id++) {
            DeliveryOrderRow d = delivery(id);
            // 同一毫秒多行：游标要带 id 才分得开
            d.updatedAt = LocalDateTime.of(2024, 1, 1, 0, 0).plusSeconds(id / 100);
            rows.add(d);
        }
        return rows;
    }

    /** 查询的 WHERE 片段与参数值拼成一段文字，用来核对游标条件。 */
    private static String sqlOf(com.baomidou.mybatisplus.core.conditions.Wrapper<?> w) {
        var q = (com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>) w;
        return q.getCustomSqlSegment() + " " + q.getParamNameValuePairs().values();
    }

    /** 前一整批都被法律保留（review 2026-12-19 P-02）：下一批从游标之后取，后面的行照常处理。 */
    @Test
    void heldRowsFillingTheFirstBatchDoNotBlockLaterRows() {
        List<DeliveryOrderRow> held = deliveries(1, AddressRetentionJob.BATCH);
        List<DeliveryOrderRow> later = deliveries(1000, 3);
        when(f.deliveries.selectList(any())).thenReturn(held, later);
        when(holds.isHeld(anyString(), anyString()))
                .thenAnswer(i -> Long.parseLong(i.<String>getArgument(1).substring(1)) < 1000);
        when(f.deliveries.update(any(), any())).thenReturn(1);

        assertThat(job.anonymizeDeliveries(LocalDateTime.of(2024, 12, 1, 0, 0))).isEqualTo(3);

        var queries = org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        org.mockito.Mockito.verify(f.deliveries, org.mockito.Mockito.times(2)).selectList(queries.capture());
        String first = sqlOf(queries.getAllValues().get(0));
        String second = sqlOf(queries.getAllValues().get(1));
        assertThat(first).doesNotContain("updated_at >").contains("ORDER BY updated_at ASC,id ASC");
        DeliveryOrderRow last = held.get(held.size() - 1);
        // 第二批：(updated_at > 游标) OR (updated_at = 游标 AND id > 游标 id)
        assertThat(second)
                .contains("updated_at >")
                .contains("id >")
                .contains("ORDER BY updated_at ASC,id ASC")
                .contains(last.updatedAt.toString())
                .contains(String.valueOf(last.id));
        assertThat(second).contains("LIMIT " + AddressRetentionJob.BATCH);
        assertThat(((com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?>)
                                queries.getAllValues().get(1))
                        .getCustomSqlSegment())
                .containsPattern(
                        "AND \\(updated_at > #\\{[^}]+} OR \\(updated_at = #\\{[^}]+} AND id > #\\{[^}]+}\\)\\)");
    }

    /** 每次运行到批数上限即停，剩下的下次再处理。 */
    @Test
    void stopsAtThePerRunBatchLimit() {
        when(f.deliveries.selectList(any())).thenAnswer(i -> deliveries(1, AddressRetentionJob.BATCH));
        when(holds.isHeld(anyString(), anyString())).thenReturn(true);

        assertThat(job.anonymizeDeliveries(LocalDateTime.of(2024, 12, 1, 0, 0))).isZero();

        org.mockito.Mockito.verify(f.deliveries, org.mockito.Mockito.times(AddressRetentionJob.MAX_BATCHES))
                .selectList(any());
        org.mockito.Mockito.verify(f.deliveries, never()).update(any(), any());
    }

    @Test
    void batchSizeAndBatchLimitAreConfigurable() {
        f.configValues.put(AddressRetentionJob.BATCH_KEY, "100");
        f.configValues.put(AddressRetentionJob.MAX_BATCHES_KEY, "3");
        when(f.deliveries.selectList(any())).thenAnswer(i -> deliveries(1, 100));
        when(holds.isHeld(anyString(), anyString())).thenReturn(true);

        job.anonymizeDeliveries(LocalDateTime.of(2024, 12, 1, 0, 0));

        var queries = org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        org.mockito.Mockito.verify(f.deliveries, org.mockito.Mockito.times(3)).selectList(queries.capture());
        assertThat(sqlOf(queries.getValue())).contains("LIMIT 100");
    }

    @Test
    void workOrdersPageByCursorToo() {
        List<ServiceWorkOrderRow> held = new java.util.ArrayList<>();
        for (long id = 1; id <= AddressRetentionJob.BATCH; id++) {
            ServiceWorkOrderRow w = new ServiceWorkOrderRow();
            w.id = id;
            w.workOrderNo = "W" + id;
            w.orderNo = "S" + id;
            w.updatedAt = LocalDateTime.of(2024, 1, 1, 0, 0);
            held.add(w);
        }
        ServiceWorkOrderRow free = new ServiceWorkOrderRow();
        free.id = 9000L;
        free.workOrderNo = "W9000";
        free.orderNo = "S9000";
        free.serviceState = "TX";
        free.serviceZip = "78701";
        free.updatedAt = LocalDateTime.of(2024, 2, 1, 0, 0);
        when(orders.selectList(any())).thenReturn(held, List.of(free));
        when(holds.isHeld(anyString(), anyString())).thenAnswer(i -> !"S9000".equals(i.getArgument(1)));
        when(orders.update(any(), any())).thenReturn(1);

        assertThat(job.anonymizeWorkOrders(LocalDateTime.of(2024, 12, 1, 0, 0))).isEqualTo(1);

        var queries = org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        org.mockito.Mockito.verify(orders, org.mockito.Mockito.times(2)).selectList(queries.capture());
        assertThat(sqlOf(queries.getAllValues().get(1)))
                .contains("updated_at >")
                .contains(String.valueOf(AddressRetentionJob.BATCH));
    }

    @Test
    void workOrdersAreAnonymizedToo() {
        ServiceWorkOrderRow w = new ServiceWorkOrderRow();
        w.id = 9L;
        w.workOrderNo = "W9";
        w.orderNo = "S9";
        w.serviceState = "TX";
        w.serviceZip = "78701";
        when(orders.selectList(any())).thenReturn(List.of(w));
        when(orders.update(any(), any())).thenReturn(1);
        assertThat(job.anonymizeWorkOrders(LocalDateTime.of(2024, 12, 1, 0, 0))).isEqualTo(1);
    }

    @Test
    void allFailedDoesNotReportSuccess() {
        JobRound.open();
        when(f.deliveries.selectList(any())).thenReturn(List.of(delivery(1)));
        when(holds.isHeld(anyString(), anyString())).thenThrow(new IllegalStateException("db down"));
        assertThatThrownBy(job::run).isInstanceOf(JobItemsFailedException.class);
        assertThat(registry.find(JobHeartbeat.METRIC)
                        .tag("job", AddressRetentionJob.NAME)
                        .gauge())
                .isNull();
        org.mockito.Mockito.verify(f.deliveries, never()).update(any(), any());
    }
}
