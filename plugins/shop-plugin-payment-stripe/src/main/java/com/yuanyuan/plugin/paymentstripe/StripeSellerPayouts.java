package com.yuanyuan.plugin.paymentstripe;

import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.PermissionException;
import com.stripe.exception.RateLimitException;
import com.stripe.exception.StripeException;
import com.stripe.param.TransferCreateParams;
import com.stripe.param.TransferListParams;
import com.stripe.param.TransferReversalCreateParams;
import com.stripe.param.TransferReversalListParams;
import com.stripe.param.v2.core.AccountCreateParams;
import com.stripe.param.v2.core.AccountCreateParams.Configuration.Recipient;
import com.stripe.param.v2.core.AccountCreateParams.Defaults.Responsibilities;
import com.stripe.param.v2.core.AccountLinkCreateParams;
import com.stripe.param.v2.core.AccountLinkCreateParams.UseCase;
import com.stripe.param.v2.core.AccountRetrieveParams;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PayoutAccount;
import com.yuanyuan.spi.payment.PayoutAccountRequest;
import com.yuanyuan.spi.payment.PayoutResult;
import com.yuanyuan.spi.payment.PayoutReversalRequest;
import com.yuanyuan.spi.payment.PayoutTransferRequest;
import com.yuanyuan.spi.payment.SellerPayoutPort;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/**
 * Stripe Connect（iteration-5 #1068）：平台收全款（separate charges and transfers），到结算时再转给商家。
 *
 * <ul>
 *   <li>账户用 Accounts v2 的收款方配置，商家用 Stripe 托管的开户页交资料、用 Express 后台看到账；手续费和亏损由平台承担
 *   <li>Stripe 会把 4xx 结果和幂等键一起存下来，余额不足后用同一个键重试只会拿到旧结果，所以键带尝试次数
 *   <li>幂等键只保留有限时间：重发时先按 transfer_group（撤回按 metadata）查有没有已成功的，避免重复转账
 * </ul>
 */
final class StripeSellerPayouts implements SellerPayoutPort {

    private static final String REVERSAL_NO = "reversal_no";

    private final StripePaymentProvider stripe;

    StripeSellerPayouts(StripePaymentProvider stripe) {
        this.stripe = stripe;
    }

    @Override
    public PayoutAccount createAccount(CallContext ctx, PayoutAccountRequest r) {
        AccountCreateParams params = AccountCreateParams.builder()
                .setContactEmail(r.email())
                .setDisplayName(r.displayName())
                .setDashboard(AccountCreateParams.Dashboard.EXPRESS)
                .setIdentity(AccountCreateParams.Identity.builder()
                        .setCountry(r.country().toLowerCase(Locale.ROOT))
                        .build())
                .setDefaults(AccountCreateParams.Defaults.builder()
                        .setResponsibilities(Responsibilities.builder()
                                .setFeesCollector(Responsibilities.FeesCollector.APPLICATION)
                                .setLossesCollector(Responsibilities.LossesCollector.APPLICATION)
                                .build())
                        .build())
                .setConfiguration(AccountCreateParams.Configuration.builder()
                        .setRecipient(Recipient.builder()
                                .setCapabilities(Recipient.Capabilities.builder()
                                        .setStripeBalance(Recipient.Capabilities.StripeBalance.builder()
                                                .setStripeTransfers(
                                                        Recipient.Capabilities.StripeBalance.StripeTransfers.builder()
                                                                .setRequested(true)
                                                                .build())
                                                .build())
                                        .build())
                                .build())
                        .build())
                .putMetadata("seller_ref", r.sellerRef())
                .addInclude(AccountCreateParams.Include.CONFIGURATION__RECIPIENT)
                .addInclude(AccountCreateParams.Include.REQUIREMENTS)
                .build();
        return account(v2(() -> stripe.client(ctx)
                .v2()
                .core()
                .accounts()
                .create(params, StripePaymentProvider.idem("seller-account:" + r.sellerRef()))
                .getLastResponse()
                .body()));
    }

    @Override
    public String onboardingLink(CallContext ctx, String channelAccountId, String returnUrl, String refreshUrl) {
        AccountLinkCreateParams params = AccountLinkCreateParams.builder()
                .setAccount(channelAccountId)
                .setUseCase(UseCase.builder()
                        .setType(UseCase.Type.ACCOUNT_ONBOARDING)
                        .setAccountOnboarding(UseCase.AccountOnboarding.builder()
                                .setCollectionOptions(UseCase.AccountOnboarding.CollectionOptions.builder()
                                        .setFields(UseCase.AccountOnboarding.CollectionOptions.Fields.EVENTUALLY_DUE)
                                        .build())
                                .setReturnUrl(returnUrl)
                                .setRefreshUrl(refreshUrl)
                                .build())
                        .build())
                .build();
        return StripeJson.text(
                v2(() -> stripe.client(ctx)
                        .v2()
                        .core()
                        .accountLinks()
                        .create(params)
                        .getLastResponse()
                        .body()),
                "url");
    }

    @Override
    public PayoutAccount queryAccount(CallContext ctx, String channelAccountId) {
        AccountRetrieveParams params = AccountRetrieveParams.builder()
                .addInclude(AccountRetrieveParams.Include.CONFIGURATION__RECIPIENT)
                .addInclude(AccountRetrieveParams.Include.REQUIREMENTS)
                .build();
        return account(v2(() -> stripe.client(ctx)
                .v2()
                .core()
                .accounts()
                .retrieve(channelAccountId, params)
                .getLastResponse()
                .body()));
    }

    @Override
    public PayoutResult transfer(CallContext ctx, PayoutTransferRequest r) {
        if (r.resend()) {
            JsonNode found = StripeJson.parse(StripePaymentProvider.call(() -> stripe.client(ctx)
                    .v1()
                    .transfers()
                    .list(TransferListParams.builder()
                            .setTransferGroup(r.transferNo())
                            .setLimit(1L)
                            .build())
                    .getLastResponse()
                    .body()));
            String id = StripeJson.text(found.path("data").path(0), "id");
            if (id != null) {
                return PayoutResult.done(id);
            }
        }
        TransferCreateParams params = TransferCreateParams.builder()
                .setAmount(StripeJson.toMinor(r.amount()))
                .setCurrency(r.amount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
                .setDestination(r.channelAccountId())
                .setTransferGroup(r.transferNo())
                .build();
        return move(() -> stripe.client(ctx)
                .v1()
                .transfers()
                .create(params, StripePaymentProvider.idem(r.transferNo() + ":" + r.attempt()))
                .getLastResponse()
                .body());
    }

    @Override
    public PayoutResult reverse(CallContext ctx, PayoutReversalRequest r) {
        if (r.resend()) {
            JsonNode found = StripeJson.parse(StripePaymentProvider.call(() -> stripe.client(ctx)
                    .v1()
                    .transfers()
                    .reversals()
                    .list(
                            r.channelTransferId(),
                            TransferReversalListParams.builder().setLimit(100L).build())
                    .getLastResponse()
                    .body()));
            for (JsonNode n : found.path("data")) {
                if (r.reversalNo().equals(StripeJson.text(n.path("metadata"), REVERSAL_NO))) {
                    return PayoutResult.done(StripeJson.text(n, "id"));
                }
            }
        }
        TransferReversalCreateParams params = TransferReversalCreateParams.builder()
                .setAmount(StripeJson.toMinor(r.amount()))
                .putMetadata(REVERSAL_NO, r.reversalNo())
                .build();
        return move(() -> stripe.client(ctx)
                .v1()
                .transfers()
                .reversals()
                .create(r.channelTransferId(), params, StripePaymentProvider.idem(r.reversalNo() + ":" + r.attempt()))
                .getLastResponse()
                .body());
    }

    /** 明确的业务拒绝变成结果；鉴权、限流、超时照常抛。 */
    private static PayoutResult move(StripePaymentProvider.StripeCall<String> c) {
        try {
            return PayoutResult.done(StripeJson.text(StripeJson.parse(c.get()), "id"));
        } catch (RateLimitException | PermissionException e) {
            throw StripePaymentProvider.translate(e);
        } catch (InvalidRequestException e) {
            Integer status = e.getStatusCode();
            if (status == null || status < 400 || status >= 500) {
                throw StripePaymentProvider.translate(e);
            }
            String code = e.getCode() == null ? "invalid_request" : e.getCode();
            return new PayoutResult(
                    code.contains("balance_insufficient") || code.contains("insufficient_funds")
                            ? PayoutResult.Outcome.INSUFFICIENT_BALANCE
                            : PayoutResult.Outcome.REJECTED,
                    null,
                    code);
        } catch (StripeException e) {
            throw StripePaymentProvider.translate(e);
        } catch (NullPointerException e) {
            throw StripePaymentProvider.malformedResponse(e);
        }
    }

    /** v2 接口的 4xx 没有专门的异常类型，按状态码归为请求非法，不当成结果未知。 */
    private static JsonNode v2(StripePaymentProvider.StripeCall<String> c) {
        return StripeJson.parse(StripePaymentProvider.call(() -> {
            try {
                return c.get();
            } catch (StripeException e) {
                Integer status = e.getStatusCode();
                if (status != null
                        && (status == 400 || status == 404 || status == 422)
                        && !(e instanceof InvalidRequestException)) {
                    throw SpiException.invalidRequest(
                            PaymentReasons.STATE, "stripe rejected the request: " + status + " " + e.getCode());
                }
                throw e;
            }
        }));
    }

    static PayoutAccount account(JsonNode a) {
        List<String> missing = new ArrayList<>();
        for (JsonNode e : a.path("requirements").path("entries")) {
            if ("user".equals(StripeJson.text(e, "awaiting_action_from"))) {
                missing.add(StripeJson.text(e, "description"));
            }
        }
        String transfers = StripeJson.text(
                a.path("configuration")
                        .path("recipient")
                        .path("capabilities")
                        .path("stripe_balance")
                        .path("stripe_transfers"),
                "status");
        PayoutAccount.Status status = switch (transfers == null ? "" : transfers) {
            case "active" -> PayoutAccount.Status.ACTIVE;
            case "unsupported" -> PayoutAccount.Status.DISABLED;
            default ->
                !missing.isEmpty()
                        ? PayoutAccount.Status.ONBOARDING
                        : "pending".equals(transfers) ? PayoutAccount.Status.REVIEWING : PayoutAccount.Status.DISABLED;
        };
        return new PayoutAccount(StripeJson.text(a, "id"), status, missing);
    }
}
