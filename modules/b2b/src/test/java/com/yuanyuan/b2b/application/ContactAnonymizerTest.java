package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository;
import com.yuanyuan.b2b.infrastructure.ContactPrivacyRepository.FileRow;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.storage.ObjectStorage;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

/** 匿名化后附件对象的重试，与留存月数的防误配。 */
class ContactAnonymizerTest {

    final ContactPrivacyRepository repo = mock(ContactPrivacyRepository.class);
    final ObjectStorage storage = mock(ObjectStorage.class);

    @SuppressWarnings("unchecked")
    ContactAnonymizer service() {
        ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        return new ContactAnonymizer(
                repo,
                mock(ContactRepository.class),
                provider,
                mock(B2bSettings.class),
                mock(ApplicationEventPublisher.class),
                Clock.systemUTC(),
                mock(PlatformTransactionManager.class));
    }

    @Test
    void filesThatKeepFailingDoNotBlockTheOnesBehindThem() {
        List<FileRow> stuck = new ArrayList<>();
        for (long id = 1; id <= 200; id++) {
            stuck.add(new FileRow(id, "stuck-" + id));
        }
        when(repo.filesToPurge(any(), eq(0L), anyInt())).thenReturn(stuck);
        when(repo.filesToPurge(any(), eq(200L), anyInt())).thenReturn(List.of(new FileRow(201, "fine")));
        doThrow(new IllegalStateException("s3 down"))
                .when(storage)
                .delete(org.mockito.ArgumentMatchers.startsWith("stuck"));
        service().purgePending();
        verify(storage).delete("fine");
        verify(repo).markFileDeleted(eq(201L), any());
        verify(repo, never()).markFileDeleted(eq(1L), any());
    }

    @Test
    void thePurgeJobRunsBothStepsEvenIfTheFirstFails() {
        AttachmentService attachments = mock(AttachmentService.class);
        ContactAnonymizer anonymizer = mock(ContactAnonymizer.class);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        when(attachments.purge()).thenThrow(new IllegalStateException("db down"));
        AttachmentPurgeJob job = new AttachmentPurgeJob(attachments, anonymizer, heartbeat);
        assertThatThrownBy(job::run).hasMessage("db down");
        verify(anonymizer).purgePending();
        // 两步都错：先出的是主因，后出的不丢
        doThrow(new IllegalStateException("s3 down")).when(anonymizer).purgePending();
        assertThatThrownBy(job::run)
                .hasMessage("db down")
                .satisfies(e -> assertThat(e.getSuppressed())
                        .singleElement()
                        .satisfies(x -> assertThat(x).hasMessage("s3 down")));
        verify(heartbeat, never()).success(anyString());
    }

    @ParameterizedTest
    @CsvSource({"24, 24", "12, 12", "120, 120", "11, 24", "0, 24", "-5, 24", "121, 24", "36, 36"})
    void retentionMonthsOutOfRangeFallBackTo24(int configured, int expected) {
        SysConfig config = mock(SysConfig.class);
        when(config.getInt("b2b.retention-months", 24)).thenReturn(configured);
        assertThat(new B2bSettings(mock(FeatureFlags.class), config).retentionMonths())
                .isEqualTo(expected);
    }
}
