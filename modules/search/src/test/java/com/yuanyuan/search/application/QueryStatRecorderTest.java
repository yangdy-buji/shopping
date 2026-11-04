package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper.StatDelta;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QueryStatRecorderTest {

    // UTC 11-04 03:00 在洛杉矶还是 11-03
    final Clock clock = Clock.fixed(Instant.parse("2026-11-04T03:00:00Z"), ZoneOffset.UTC);
    final SearchQueryStatMapper mapper = mock(SearchQueryStatMapper.class);
    final QueryStatRecorder recorder = new QueryStatRecorder(mapper, clock, Duration.ofSeconds(30));

    @SuppressWarnings("unchecked")
    List<StatDelta> flushed() {
        ArgumentCaptor<List<StatDelta>> rows = ArgumentCaptor.forClass(List.class);
        recorder.flush();
        verify(mapper).accumulate(rows.capture());
        return rows.getValue();
    }

    @Test
    void aggregatesPerBizDateInLosAngeles() {
        recorder.recordSearch("mug", false);
        recorder.recordSearch("mug", true);
        recorder.recordClick(" MUG ");
        assertThat(flushed()).containsExactly(new StatDelta(LocalDate.parse("2026-11-03"), "mug", 2, 1, 1));
    }

    @Test
    void sensitiveQueriesNeverReachTheDatabase() {
        recorder.recordSearch("jane@example.com", true);
        recorder.recordSearch("4155550123", true);
        recorder.recordClick("123 main st");
        recorder.flush();
        verify(mapper, never()).accumulate(anyList());
    }

    @Test
    void flushIsEmptyAfterSuccessAndRestoresOnFailure() {
        recorder.recordSearch("mug", false);
        doThrow(new RuntimeException("db down")).when(mapper).accumulate(anyList());
        recorder.flush();
        recorder.flush();
        // 第一次失败放回缓冲，第二次重试同样的计数
        verify(mapper, times(2)).accumulate(List.of(new StatDelta(LocalDate.parse("2026-11-03"), "mug", 1, 0, 0)));
    }

    @Test
    void bufferIsBounded() {
        for (int i = 0; i < QueryStatRecorder.MAX_KEYS + 50; i++) {
            recorder.recordSearch("term " + i, false);
        }
        assertThat(flushedAllBatches()).hasSize(QueryStatRecorder.MAX_KEYS);
    }

    @SuppressWarnings("unchecked")
    private List<StatDelta> flushedAllBatches() {
        ArgumentCaptor<List<StatDelta>> rows = ArgumentCaptor.forClass(List.class);
        recorder.flush();
        verify(mapper, org.mockito.Mockito.atLeastOnce()).accumulate(rows.capture());
        return rows.getAllValues().stream().flatMap(List::stream).toList();
    }
}
