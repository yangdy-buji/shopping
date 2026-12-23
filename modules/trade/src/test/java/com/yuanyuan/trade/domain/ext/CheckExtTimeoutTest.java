package com.yuanyuan.trade.domain.ext;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ext.Extension;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.PlatformExtension;
import com.yuanyuan.trade.api.TradeError;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 加购与提交校验首次调用偏慢（超过缺省 100 毫秒）时照常给出判定，不按超时拒绝买家（变更 platform-spi #939）。 */
class CheckExtTimeoutTest {

    private static final BizContext SELF = BizContext.of("self.vsmall.2c");
    private static final long SLOW_FIRST_CALL_MILLIS = 200;

    @Extension(point = CartAddCheckExt.class, match = "*")
    static class SlowCartCheck extends PlatformExtension implements CartAddCheckExt {
        @Override
        public MessageText check(OfferSnapshotView offer) {
            pause();
            return null;
        }
    }

    @Extension(point = OrderSubmitCheckExt.class, match = "*")
    static class SlowSubmitCheck extends PlatformExtension implements OrderSubmitCheckExt {
        @Override
        public ErrorCode check(
                Map<String, ExtDefinitionView> defs, OfferSnapshotView offer, Map<String, String> attrs) {
            pause();
            return TradeError.TRADE_EXT_ATTR_REQUIRED;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(SLOW_FIRST_CALL_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void slowCartCheckStillPasses() {
        ExtensionExecutor extensions = ExtensionExecutor.of(new SlowCartCheck());
        assertThat(extensions.all(CartAddCheckExt.class, SELF, c -> c.check(null)))
                .isEmpty();
    }

    @Test
    void slowSubmitCheckStillReturnsItsVerdict() {
        ExtensionExecutor extensions = ExtensionExecutor.of(new SlowSubmitCheck());
        assertThat(extensions.all(OrderSubmitCheckExt.class, SELF, c -> c.check(Map.of(), null, Map.of())))
                .containsExactly(TradeError.TRADE_EXT_ATTR_REQUIRED);
    }
}
