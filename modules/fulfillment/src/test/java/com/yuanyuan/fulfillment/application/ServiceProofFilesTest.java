package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** 工单凭证文件（变更 iteration-5 #283）：只收图片、键绑定工单、只为签发的键签名。 */
class ServiceProofFilesTest {

    static final String ISSUED = "service/WO1/123e4567-e89b-12d3-a456-426614174000.jpg";

    final ObjectStorage storage = mock(ObjectStorage.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);

    final ServiceProofFiles files = new ServiceProofFiles(provider);

    ServiceProofFilesTest() {
        when(provider.getIfAvailable()).thenReturn(storage);
    }

    static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(FulfillmentError.FUL_PROOF_FILE_INVALID.name()));
    }

    @Test
    void presignsImagesUnderThePrivatePrefixOfTheWorkOrder() {
        when(storage.presignPut(anyString(), eq("image/png"), eq(10L), any()))
                .thenReturn(new ObjectStorage.PresignedPut("https://s3/put", Instant.EPOCH));
        var v = files.presign("WO1", new ProofUploadCommand("image/png", 10));
        assertThat(v.fileKey()).startsWith("service/WO1/").endsWith(".png");
        assertThat(ServiceProofFiles.isOurs(v.fileKey())).isTrue();
        assertThat(ObjectStorage.PUBLIC_PREFIXES).noneMatch(p -> v.fileKey().startsWith(p));
        assertThat(v.putUrl()).isEqualTo("https://s3/put");
    }

    @Test
    void rejectsOtherTypesEmptyAndOversizedFiles() {
        assertInvalid(() -> files.presign("WO1", new ProofUploadCommand("application/pdf", 10)));
        assertInvalid(() -> files.presign("WO1", new ProofUploadCommand("image/jpeg", 0)));
        assertInvalid(
                () -> files.presign("WO1", new ProofUploadCommand("image/jpeg", ServiceProofFiles.MAX_BYTES + 1)));
        assertInvalid(() -> files.presign("WO1", null));
        verify(storage, never()).presignPut(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void uploadsAreRefusedWithoutObjectStorage() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertInvalid(() -> files.presign("WO1", new ProofUploadCommand("image/jpeg", 10)));
        assertInvalid(() -> files.requireIssued("WO1", ISSUED));
    }

    @Test
    void onlyAcceptsKeysIssuedForThisWorkOrderAndActuallyUploaded() {
        when(storage.exists(ISSUED)).thenReturn(true);
        files.requireIssued("WO1", ISSUED);
        assertInvalid(() -> files.requireIssued("WO2", ISSUED));
        assertInvalid(() -> files.requireIssued("WO1", "s/after.jpg"));
        assertInvalid(() -> files.requireIssued("WO1", "service/WO1/../WO2/a.jpg"));
        assertInvalid(() -> files.requireIssued("WO1", null));
        when(storage.exists(ISSUED)).thenReturn(false);
        assertInvalid(() -> files.requireIssued("WO1", ISSUED));
    }

    @Test
    void signsAndDeletesOnlyIssuedKeys() {
        when(storage.presignGet(ISSUED, ServiceProofFiles.GET_TTL))
                .thenReturn(new ObjectStorage.PresignedGet("https://s3/get", Instant.EPOCH));
        assertThat(files.url(ISSUED)).isEqualTo("https://s3/get");
        assertThat(files.url("product/2026/1.jpg")).isNull();
        assertThat(files.url(null)).isNull();
        files.delete(ISSUED);
        verify(storage).delete(ISSUED);
        files.delete("product/2026/1.jpg");
        verify(storage, never()).delete("product/2026/1.jpg");
    }

    @Test
    void deleteFailsLoudlyWithoutObjectStorageSoTheRowIsKeptForRetry() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertThatThrownBy(() -> files.delete(ISSUED)).isInstanceOf(IllegalStateException.class);
    }
}
