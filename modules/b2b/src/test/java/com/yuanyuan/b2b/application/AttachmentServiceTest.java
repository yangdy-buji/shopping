package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository.BoundRow;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository.PurgeRow;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.storage.ObjectStorage;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

/** 附件的对象与行的先后、失败时的收拾。 */
class AttachmentServiceTest {

    static final byte[] PDF = "%PDF-1.7\nminimal".getBytes(StandardCharsets.US_ASCII);

    final AttachmentRepository repo = mock(AttachmentRepository.class);
    final ContactRepository contacts = mock(ContactRepository.class);
    final ObjectStorage storage = mock(ObjectStorage.class);
    final B2bSecrets secrets = mock(B2bSecrets.class);
    final B2bSettings settings = mock(B2bSettings.class);
    AttachmentService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        service = service(provider);
        when(settings.uploadMaxBytes()).thenReturn(1000);
        when(secrets.uploadTokenHash(anyString())).thenReturn("h");
    }

    AttachmentService service(ObjectProvider<ObjectStorage> provider) {
        return new AttachmentService(
                repo,
                contacts,
                provider,
                secrets,
                settings,
                () -> 42L,
                Clock.fixed(Instant.parse("2026-11-24T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void theObjectIsWrittenBeforeTheRowAndRemovedWhenTheRowFails() {
        doThrow(new IllegalStateException("db down"))
                .when(repo)
                .insert(anyLong(), anyString(), anyString(), any(), anyString(), anyLong(), any(), any());
        assertThatThrownBy(() -> service.upload("a.pdf", PDF, null)).hasMessage("db down");
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        InOrder order = inOrder(storage, repo);
        order.verify(storage).put(key.capture(), anyString(), any());
        order.verify(repo).insert(anyLong(), anyString(), anyString(), any(), anyString(), anyLong(), any(), any());
        order.verify(storage).delete(key.getValue());
        assertThat(key.getValue()).startsWith("b2b/attachment/2026/11/42-").endsWith(".pdf");
    }

    @Test
    void aFailedObjectWriteLeavesNoRow() {
        doThrow(new IllegalStateException("s3 down")).when(storage).put(anyString(), anyString(), any());
        assertThatThrownBy(() -> service.upload("a.pdf", PDF, null)).hasMessage("s3 down");
        verify(repo, never()).insert(anyLong(), anyString(), anyString(), any(), anyString(), anyLong(), any(), any());
    }

    @Test
    void purgeSkipsWhatWasBoundMeanwhileAndGoesOnAfterAFailure() {
        when(repo.purgeable(any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new PurgeRow(1, "k1"), new PurgeRow(2, "k2"), new PurgeRow(3, "k3")));
        when(repo.claimPurge(org.mockito.ArgumentMatchers.eq(1L), any())).thenReturn(0);
        when(repo.claimPurge(org.mockito.ArgumentMatchers.eq(2L), any())).thenReturn(1);
        when(repo.claimPurge(org.mockito.ArgumentMatchers.eq(3L), any())).thenReturn(1);
        doThrow(new IllegalStateException("s3 down")).when(storage).delete("k2");
        assertThat(service.purge()).isEqualTo(1);
        verify(storage, never()).delete("k1");
        verify(repo, never()).deletePurged(2L);
        verify(repo).deletePurged(3L);
    }

    @SuppressWarnings("unchecked")
    @Test
    void withoutObjectStorageUploadsAreUnavailable() {
        AttachmentService none = service(mock(ObjectProvider.class));
        assertThatThrownBy(() -> none.upload("a.pdf", PDF, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_UNAVAILABLE));
    }

    @Test
    void atMostFourAttachmentsAreReadAtTheSameTime() throws Exception {
        when(repo.findBound(1L))
                .thenReturn(Optional.of(new BoundRow(1L, "k", null, "application/pdf", 3, "IQ1", "OP1")));
        CountDownLatch inside = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        when(storage.get(anyString(), anyLong())).thenAnswer(x -> {
            inside.countDown();
            go.await();
            return Optional.of(PDF);
        });
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) {
                pool.submit(() -> service.read(1L, 7L));
            }
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.read(1L, 7L))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_RATE_LIMITED));
            go.countDown();
        }
        assertThat(service.read(1L, 7L).bytes()).isEqualTo(PDF);
    }
}
