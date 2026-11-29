package com.yuanyuan.web.admin.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.AccountView;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 改价日志显示操作人姓名（变更 iteration-5 #793）：同一请求每人只查一次；系统操作与已删账号为 null。 */
class OperatorNamesTest {

    @Test
    void resolvesNamesOncePerAccountAndNullForSystemOrMissing() {
        AdminAccountApi accounts = mock(AdminAccountApi.class);
        when(accounts.getAccount(7L))
                .thenReturn(new AccountView(7L, "ops@example.test", "Alice Ops", "ACTIVE", true, List.of(), null));
        when(accounts.getAccount(8L)).thenThrow(new BizException(CommonError.COMMON_NOT_FOUND));
        OperatorNames names = new OperatorNames(accounts);

        assertThat(names.of(7L)).isEqualTo("Alice Ops");
        assertThat(names.of(7L)).isEqualTo("Alice Ops");
        assertThat(names.of(8L)).isNull();
        assertThat(names.of(0L)).isNull();
        verify(accounts, times(1)).getAccount(7L);
        verify(accounts, never()).getAccount(0L);
    }
}
