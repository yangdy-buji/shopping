package com.yuanyuan.product.application.review;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore;
import com.yuanyuan.product.infrastructure.review.ReviewInteractionStore;
import com.yuanyuan.product.infrastructure.review.ReviewStore;
import com.yuanyuan.product.infrastructure.review.ReviewStore.MediaRow;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 变更 iteration-5 #833：评价图片下线先改记录，对象存储里的文件在事务提交后才删。 */
class ReviewMediaDropTest {

    final ReviewStore store = mock(ReviewStore.class);
    final ReviewMedia media = mock(ReviewMedia.class);

    @SuppressWarnings("unchecked")
    final ReviewCore core = new ReviewCore(
            mock(ProductSupport.class),
            store,
            mock(ReviewEligibilityStore.class),
            mock(ReviewInteractionStore.class),
            media,
            mock(ApplicationEventPublisher.class),
            (ObjectProvider<SysConfig>) mock(ObjectProvider.class));

    final MediaRow row = new MediaRow(9L, 1L, "raw/9.jpg", "https://static/p/9.jpg", "APPROVED", 0, LocalDateTime.MIN);

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void insideATransactionObjectsAreDeletedOnlyAfterCommit() {
        when(media.publicKey("https://static/p/9.jpg")).thenReturn("p/9.jpg");
        TransactionSynchronizationManager.initSynchronization();

        core.dropOne(row);

        verify(store).setMedia(eq(9L), eq("DELETED"), isNull(), any());
        verify(media, never()).delete(anyString());
        // 回滚时不会走到 afterCommit：文件保留，记录也随事务回滚
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(media).delete("raw/9.jpg");
        verify(media).delete("p/9.jpg");
    }

    @Test
    void withoutATransactionObjectsAreDeletedImmediatelyAndFailuresAreSwallowed() {
        when(media.publicKey("https://static/p/9.jpg")).thenReturn("p/9.jpg");
        doThrow(new IllegalStateException("s3 down")).when(media).delete("raw/9.jpg");

        core.dropOne(row);

        verify(store).setMedia(eq(9L), eq("DELETED"), isNull(), any());
        verify(media).delete("raw/9.jpg");
    }
}
