package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuanyuan.user.api.AuditApi.AuditRecordCommand;
import com.yuanyuan.user.infrastructure.OperationLogMapper;
import com.yuanyuan.user.infrastructure.OperationLogRow;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * operation_log.request_id 为 VARCHAR(64)。接口层把幂等键拼成 “动作:调用方 requestId”，调用方键较长
 * （如 “inventory:adjustment:submit:” + 40 字符）时超长，曾导致整个事务回滚、返回 500。
 * 超长时改存确定性的哈希，同一请求得到同一键，幂等不变。
 */
class AuditServiceRequestIdTest {

    private final OperationLogMapper logs = mock(OperationLogMapper.class);
    private final AuditService service =
            new AuditService(logs, JsonMapper.builder().build(), Clock.systemUTC());

    private String stored(String requestId) {
        service.record(new AuditRecordCommand(
                requestId,
                "ADMIN",
                1L,
                1L,
                "inventory:adjustment:submit",
                "STOCK_ADJUSTMENT",
                "ADJ1",
                Map.of(),
                null,
                null));
        ArgumentCaptor<OperationLogRow> row = ArgumentCaptor.forClass(OperationLogRow.class);
        verify(logs, org.mockito.Mockito.atLeastOnce()).insert(row.capture());
        return row.getValue().requestId;
    }

    @Test
    void shortKeyStoredAsIs() {
        String key = "inventory:adjustment:submit:" + "a".repeat(36);
        assertThat(key).hasSize(64);
        assertThat(stored(key)).isEqualTo(key);
    }

    @Test
    void overlongKeyIsHashedDeterministicallyWithinColumnLimit() {
        String key = "inventory:adjustment:submit:vsmall-demo:inbound:2120359114681016322";
        assertThat(key.length()).isGreaterThan(64);
        String first = stored(key);
        assertThat(first).hasSizeLessThanOrEqualTo(64).isNotEqualTo(key);
        assertThat(stored(key)).isEqualTo(first);
        assertThat(stored(key + "x")).isNotEqualTo(first);
    }

    @Test
    void nullKeyGetsRandomToken() {
        service.record(new AuditRecordCommand(null, "ADMIN", 1L, 1L, "a", "T", "1", null, null, null));
        ArgumentCaptor<OperationLogRow> row = ArgumentCaptor.forClass(OperationLogRow.class);
        verify(logs).insert(row.capture());
        assertThat(row.getValue().requestId).isNotBlank().hasSizeLessThanOrEqualTo(64);
        verify(logs).insert(any(OperationLogRow.class));
    }

    @Test
    void overlongTargetIdIsShortenedAndFullListKeptInDetail() {
        String ids = String.join(",", java.util.Collections.nCopies(5, "2120377780134948865"));
        service.record(new AuditRecordCommand(
                null, "ADMIN", 1L, 1L, "product:offer:off-shelf", "OFFER", ids, Map.of("reason", "demo"), null, null));
        ArgumentCaptor<OperationLogRow> row = ArgumentCaptor.forClass(OperationLogRow.class);
        verify(logs).insert(row.capture());
        OperationLogRow r = row.getValue();
        assertThat(r.targetId)
                .hasSizeLessThanOrEqualTo(64)
                .startsWith("2120377780134948865")
                .endsWith("(5)");
        assertThat(r.detail).contains("\"targetIds\"").contains(ids).contains("\"reason\"");
    }

    @Test
    void shortTargetIdUnchanged() {
        service.record(new AuditRecordCommand(null, "ADMIN", 1L, 1L, "a", "OFFER", "123", null, null, null));
        ArgumentCaptor<OperationLogRow> row = ArgumentCaptor.forClass(OperationLogRow.class);
        verify(logs).insert(row.capture());
        assertThat(row.getValue().targetId).isEqualTo("123");
        assertThat(row.getValue().detail).isNull();
    }
}
