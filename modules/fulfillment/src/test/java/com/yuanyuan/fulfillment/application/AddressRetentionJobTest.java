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
