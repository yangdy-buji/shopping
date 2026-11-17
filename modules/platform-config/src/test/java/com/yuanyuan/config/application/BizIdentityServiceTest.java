package com.yuanyuan.config.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ShipNodeType;
import com.yuanyuan.config.infrastructure.BizIdentityMapper;
import com.yuanyuan.config.infrastructure.BizIdentityRow;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class BizIdentityServiceTest {

    private static BizIdentityRow row(String code, String parent, String status) {
        BizIdentityRow r = new BizIdentityRow();
        r.code = code;
        r.name = code;
        r.parentCode = parent;
        r.status = status;
        r.version = 1;
        r.updatedAt = LocalDateTime.of(2026, 11, 16, 0, 0);
        return r;
    }

    @Test
    void listsRootFirstAndResolvesFromSnapshot() {
        BizIdentityMapper mapper = mock(BizIdentityMapper.class);
        BizIdentityRow noVersion = row("voucher.self.vsmall.2c", "self.vsmall.2c", "ACTIVE");
        noVersion.version = null;
        noVersion.updatedAt = null;
        when(mapper.selectList(any()))
                .thenReturn(List.of(
                        row("dropship.self.vsmall.2c", "self.vsmall.2c", "DISABLED"),
                        noVersion,
                        row("self.vsmall.2c", "vsmall.2c", "ACTIVE"),
                        row("2c", null, "ACTIVE"),
                        row("vsmall.2c", "2c", "ACTIVE")));
        DbConfigTest.MutableClock clock = new DbConfigTest.MutableClock();
        BizIdentityService service = new BizIdentityService(mapper, clock);

        assertThat(service.list())
                .extracting(BizIdentityView::code)
                .containsExactly(
                        "2c", "vsmall.2c", "self.vsmall.2c", "dropship.self.vsmall.2c", "voucher.self.vsmall.2c");
        assertThat(service.list().get(4).version()).isEqualTo(1);
        assertThat(service.list().get(4).updatedAt()).isNull();
        assertThat(service.list().get(3).active()).isFalse();
        assertThat(service.exists("vsmall.2c")).isTrue();
        assertThat(service.exists("s1024.vsmall.2c")).isFalse();
        assertThat(service.resolve(1, FulfillmentType.VOUCHER, null).code()).isEqualTo("voucher.self.vsmall.2c");
        assertThat(service.resolve(1, FulfillmentType.CREDENTIAL, ShipNodeType.SELF_OPERATED)
                        .code())
                .isEqualTo("self.vsmall.2c");
        // 30 秒快照：期间只读一次库
        verify(mapper, times(1)).selectList(any());
    }
}
