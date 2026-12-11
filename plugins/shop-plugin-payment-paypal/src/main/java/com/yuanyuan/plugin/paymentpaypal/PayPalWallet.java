package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.WalletOrder;
import com.yuanyuan.spi.payment.WalletOrderRequest;
import com.yuanyuan.spi.payment.WalletPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** PayPal 钱包：落单前建 PayPal 订单。 */
final class PayPalWallet implements WalletPort {

    private final PayPalClient client;

    PayPalWallet(PayPalClient client) {
        this.client = client;
    }

    @Override
    public WalletOrder createWalletOrder(CallContext ctx, WalletOrderRequest cmd) {
        ObjectNode body = PayPalJson.JSON.createObjectNode();
        body.put("intent", "CAPTURE");
        ArrayNode units = body.putArray("purchase_units");
        ObjectNode unit = units.addObject();
        unit.put("reference_id", "default");
        ObjectNode amount = unit.putObject("amount");
        amount.put("currency_code", cmd.amount().currency().getCurrencyCode());
        amount.put("value", PayPalJson.value(cmd.amount()));
        if (cmd.payerBinding() != null) {
            unit.put("custom_id", cmd.payerBinding());
        }
        if (cmd.description() != null) {
            unit.put(
                    "description",
                    cmd.description().length() > 127 ? cmd.description().substring(0, 127) : cmd.description());
        }
        ObjectNode xp = body.putObject("payment_source").putObject("paypal").putObject("experience_context");
        xp.put("shipping_preference", "NO_SHIPPING"); // 收货地址以本站为准，不用 PayPal 账户里的地址
        xp.put("user_action", "PAY_NOW");
        String brand = ctx.setting("brand-name").orElse("");
        if (!brand.isBlank()) {
            xp.put("brand_name", brand);
        }
        if (cmd.returnUrl() != null) {
            xp.put("return_url", cmd.returnUrl());
        }
        if (cmd.cancelUrl() != null) {
            xp.put("cancel_url", cmd.cancelUrl());
        }
        JsonNode order = client.callOrFail(ctx, "POST", "/v2/checkout/orders", body.toString(), cmd.requestId());
        return PayPalJson.walletOrder(order);
    }

    @Override
    public WalletOrder queryWalletOrder(CallContext ctx, String channelOrderId) {
        return PayPalJson.walletOrder(client.getOrder(ctx, channelOrderId));
    }

    /** PayPal Vault 一期不做。 */
    @Override
    public String ensureCustomer(CallContext ctx, String payerRef) {
        throw SpiException.unsupported("ensureCustomer");
    }

    @Override
    public void detachPaymentMethod(CallContext ctx, String channelPaymentMethodId) {
        throw SpiException.unsupported("detachPaymentMethod");
    }
}
