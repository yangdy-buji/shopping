package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.application.StaffDirectory.Staff;
import com.yuanyuan.b2b.infrastructure.AssignRepository;
import com.yuanyuan.user.api.Permissions;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 轮转时间列只到毫秒：两次相隔不到 1 毫秒也不能并列。 */
class OpportunityAssignerTest {

    static final LocalDateTime T = LocalDateTime.parse("2026-11-24T00:00:00.500");

    final AssignRepository repo = mock(AssignRepository.class);
    final OpportunityAssigner assigner = new OpportunityAssigner(repo);
    final Map<Long, LocalDateTime> stored = new HashMap<>();
    final Roster roster = new Roster(List.of(sales(1), sales(2)));

    static Staff sales(long id) {
        return new Staff(id, id + "@staff.example.test", Set.of(Permissions.B2B_OPPORTUNITY));
    }

    @BeforeEach
    void storeToTheMillisecond() {
        when(repo.lastAssigned(any())).thenAnswer(i -> new HashMap<>(stored));
        doAnswer(i -> stored.put(
                        i.getArgument(0), i.<LocalDateTime>getArgument(1).truncatedTo(ChronoUnit.MILLIS)))
                .when(repo)
                .assigned(anyLong(), any());
    }

    @Test
    void assignmentsWithinOneMillisecondStillAlternate() {
        stored.put(1L, T.minus(1, ChronoUnit.MILLIS));
        stored.put(2L, T);
        LocalDateTime now = T.plus(Duration.ofNanos(300_000));
        assertThat(assigner.assign(null, roster, now).staffId()).isEqualTo(1);
        assertThat(stored.get(1L)).isAfter(T);
        assertThat(assigner.assign(null, roster, now).staffId()).isEqualTo(2);
        assertThat(assigner.assign(null, roster, now).staffId()).isEqualTo(1);
    }

    @Test
    void aClockThatGoesBackDoesNotRepeatAnyone() {
        assertThat(assigner.assign(null, roster, T).staffId()).isEqualTo(1);
        assertThat(assigner.assign(null, roster, T.minusHours(1)).staffId()).isEqualTo(2);
        assertThat(assigner.assign(null, roster, T.minusHours(1)).staffId()).isEqualTo(1);
    }
}
