package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.LabelPrintApi.PrintJob;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 面单自动打印队列（cn-#165）：领取、读面单与回报。 */
@SuppressWarnings("unchecked")
class LabelPrintQueueTest {

    final StoreFixture f = new StoreFixture();
    final LabelFiles files = mock(LabelFiles.class);
    final LabelPrintQueue queue = new LabelPrintQueue(f.store, files);

    static PackageRow pkg(String no, String status) {
        PackageRow p = new PackageRow();
        p.packageNo = no;
        p.bizNo = "DL-" + no;
        p.sellerId = 1L;
        p.direction = "OUTBOUND";
        p.status = status;
        p.printAttempts = 0;
        return p;
    }

    @Test
    void claimsTheNextOneWhenAnotherComputerWasFaster() {
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of(pkg("A", "LABELED"), pkg("B", "LABELED")));
        when(f.packages.update(any(), any(Wrapper.class))).thenReturn(0, 1);
        assertThat(queue.claimNext(1)).contains(new PrintJob("B", "DL-B"));
    }

    @Test
    void nothingToPrint() {
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of());
        assertThat(queue.claimNext(1)).isEmpty();
        verify(f.packages, never()).update(any(), any(Wrapper.class));
    }

    @Test
    void readsOnlyClaimedLabelsOfThisSellerThatAreNotVoided() {
        PackageRow p = pkg("A", "LABELED");
        when(f.packages.selectOne(any(Wrapper.class))).thenReturn(p);
        assertThatThrownBy(() -> queue.label(1, "A")).isInstanceOf(BizException.class);

        p.printClaimedAt = LocalDateTime.of(2026, 12, 1, 12, 0);
        byte[] pdf = {1};
        when(files.load(p)).thenReturn(pdf);
        assertThat(queue.label(1, "A")).isSameAs(pdf);
        assertThatThrownBy(() -> queue.label(2, "A")).isInstanceOf(BizException.class);

        p.status = "VOIDED";
        assertThatThrownBy(() -> queue.label(1, "A")).isInstanceOf(BizException.class);
    }
}
