package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.fulfillment.infrastructure.LabelFileMapper;
import com.yuanyuan.fulfillment.infrastructure.LabelFileRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

/** 面单文件留存（cn-#93）：打单后取回加密保存，打印读已存的，取不到不影响打单。 */
@SuppressWarnings("unchecked")
class LabelFilesTest {

    static final byte[] PDF = "%PDF-1.4 label".getBytes(StandardCharsets.UTF_8);
    static final byte[] SEALED = {9, 9, 9};

    final StoreFixture f = new StoreFixture();
    final LabelFileMapper mapper = mock(LabelFileMapper.class);
    final ChannelLogisticsApi channel = mock(ChannelLogisticsApi.class);
    final LabelFiles files = new LabelFiles(f.store, mapper, channel);

    @BeforeEach
    void cipher() {
        when(f.cipher.encrypt(PDF)).thenReturn(SEALED);
        when(f.cipher.decrypt(SEALED)).thenReturn(PDF);
    }

    static PackageRow pkg(String no, String url, String format) {
        PackageRow p = new PackageRow();
        p.packageNo = no;
        p.provider = "kdniao";
        p.labelUrl = url;
        p.labelFormat = format;
        return p;
    }

    @Test
    void storesTheFileEncryptedRightAfterLabeling() {
        when(channel.fetchLabel("kdniao", "kdniao:SF:O-1:SF1")).thenReturn(PDF);

        files.keep(pkg("PK1", "kdniao:SF:O-1:SF1", "PDF"));

        ArgumentCaptor<LabelFileRow> saved = ArgumentCaptor.forClass(LabelFileRow.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().packageNo).isEqualTo("PK1");
        assertThat(saved.getValue().content).isEqualTo(SEALED);
        assertThat(saved.getValue().expiresAt).isEqualTo(LocalDateTime.parse("2026-12-31T12:00:00"));
    }

    @Test
    void printingReadsTheStoredFileWithoutCallingTheProvider() {
        LabelFileRow row = new LabelFileRow();
        row.content = SEALED;
        when(mapper.selectById("PK1")).thenReturn(row);

        assertThat(files.load(pkg("PK1", "kdniao:SF:O-1:SF1", "PDF"))).isEqualTo(PDF);
        verify(channel, never()).fetchLabel(anyString(), anyString());
    }

    @Test
    void downloadableLabelsAndHtmlTemplatesAreNotStored() {
        PackageRow easypost = pkg("PK2", "https://easypost-files.example/label.pdf", "PDF");
        when(channel.fetchLabel("kdniao", easypost.labelUrl)).thenReturn(PDF);

        files.keep(easypost);
        files.keep(pkg("PK3", "kdniao:ZTO:O-2:73", "HTML"));

        verify(channel, never()).fetchLabel(anyString(), anyString());
        assertThat(files.load(easypost)).isEqualTo(PDF);
        verify(mapper, never()).insert(any(LabelFileRow.class));
    }

    @Test
    void aFailedFetchDoesNotBreakLabelingAndNonPdfIsNotStored() {
        PackageRow p = pkg("PK1", "kdniao:SF:O-1:SF1", "PDF");
        when(channel.fetchLabel("kdniao", p.labelUrl)).thenReturn("<html>".getBytes(StandardCharsets.UTF_8));

        assertThatCode(() -> files.keep(p)).doesNotThrowAnyException();
        assertThatThrownBy(() -> files.load(p)).isInstanceOf(IllegalStateException.class);
        verify(mapper, never()).insert(any(LabelFileRow.class));
    }

    @Test
    void theRetryJobContinuesAfterAFailureAndToleratesConcurrentStores() {
        PackageRow bad = pkg("PK1", "kdniao:SF:O-1:SF1", "PDF");
        PackageRow good = pkg("PK2", "kdniao:SF:O-2:SF2", "PDF");
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of(bad, good));
        when(channel.fetchLabel("kdniao", bad.labelUrl)).thenThrow(new IllegalStateException("timeout"));
        when(channel.fetchLabel("kdniao", good.labelUrl)).thenReturn(PDF);
        when(mapper.insert(any(LabelFileRow.class))).thenThrow(new DuplicateKeyException("PK2"));

        assertThat(files.fetchMissing(10)).isEqualTo(1);

        ArgumentCaptor<Wrapper<PackageRow>> query = ArgumentCaptor.forClass(Wrapper.class);
        verify(f.packages).selectList(query.capture());
        assertThat(query.getValue().getSqlSegment()).contains("NOT EXISTS", "package_label_file", "LIMIT 10");
    }
}
