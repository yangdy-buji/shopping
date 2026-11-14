package com.yuanyuan.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.TxnStatus;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PaymentMappingsTest {

    @Test
    void channelStatusToTxnStatus() {
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.REQUIRES_PAYMENT_METHOD))
                .isEqualTo(TxnStatus.CREATED);
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.REQUIRES_ACTION)).isEqualTo(TxnStatus.PROCESSING);
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.PROCESSING)).isEqualTo(TxnStatus.PROCESSING);
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.SUCCEEDED)).isEqualTo(TxnStatus.SUCCEEDED);
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.FAILED)).isEqualTo(TxnStatus.FAILED);
        assertThat(PaymentMappings.toTxnStatus(ChannelStatus.CANCELED)).isEqualTo(TxnStatus.CANCELED);
    }

    @Test
    void enumsMapByName() {
        for (var r : com.yuanyuan.channel.payment.api.FailReason.values()) {
            assertThat(PaymentMappings.toFailReason(r).name()).isEqualTo(r.name());
        }
        assertThat(PaymentMappings.toFailReason(null)).isEqualTo(FailReason.UNKNOWN);
        for (PaymentMethodType m : PaymentMethodType.values()) {
            if (m == PaymentMethodType.NONE) {
                continue;
            }
            assertThat(PaymentMappings.fromChannel(PaymentMappings.toChannel(m)))
                    .isEqualTo(m);
        }
        // NONE（零元单内部“无需支付”）永不映射到渠道（变更 iteration-5 #781）
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PaymentMappings.toChannel(PaymentMethodType.NONE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(PaymentMappings.failReason("CARD_DECLINED")).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(PaymentMappings.failReason("whatever")).isEqualTo(FailReason.UNKNOWN);
        assertThat(PaymentMappings.failReason(null)).isNull();
    }

    @Test
    void buyerMessagesAreGeneric() {
        for (FailReason r : FailReason.values()) {
            assertThat(PaymentMappings.buyerMessage(r)).isNotBlank().doesNotContainIgnoringCase("fraud");
        }
        assertThat(PaymentMappings.buyerMessage(null)).isNull();
    }

    @Test
    void moneyAndTime() {
        assertThat(PaymentMappings.money(null, "USD")).isNull();
        assertThat(PaymentMappings.money(new BigDecimal("1.5"), null).toPlainString())
                .isEqualTo("1.50");
        Instant i = Instant.parse("2026-11-23T10:00:00Z");
        assertThat(PaymentMappings.instant(PaymentMappings.utc(i))).isEqualTo(i);
        assertThat(PaymentMappings.utc(null)).isNull();
        assertThat(PaymentMappings.instant(null)).isNull();
    }
}
