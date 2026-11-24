package com.yuanyuan.web.admin.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.storage.ObjectStorage;
import org.junit.jupiter.api.Test;

/** 展示地址只给公开前缀的 key；空、空白和私有 key（售后凭证等）没有地址。 */
class B2bAdminSupportTest {

    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final B2bAdminSupport support = new B2bAdminSupport(null, null, null, storage);

    B2bAdminSupportTest() {
        when(storage.publicUrl(anyString())).thenAnswer(i -> "https://cdn.test/" + i.getArgument(0));
    }

    @Test
    void publicPrefixesGetAnUrl() {
        assertThat(support.mediaUrl("product/2026/11/a.jpg")).isEqualTo("https://cdn.test/product/2026/11/a.jpg");
        assertThat(support.mediaUrl("assets/x.png")).isEqualTo("https://cdn.test/assets/x.png");
    }

    @Test
    void nonPublicOrEmptyKeysHaveNoUrl() {
        assertThat(support.mediaUrl("aftersale/2026/11/proof.jpg")).isNull();
        assertThat(support.mediaUrl("other/a.jpg")).isNull();
        assertThat(support.mediaUrl("")).isNull();
        assertThat(support.mediaUrl("  ")).isNull();
        assertThat(support.mediaUrl(null)).isNull();
    }
}
