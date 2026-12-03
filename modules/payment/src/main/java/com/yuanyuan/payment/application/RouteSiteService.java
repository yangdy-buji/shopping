package com.yuanyuan.payment.application;

import com.yuanyuan.payment.api.PaymentRouteSiteApi;
import com.yuanyuan.payment.infrastructure.ProviderRouteMapper;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 见 {@link PaymentRouteSiteApi}。币种条件为空的行（适用任意币种）视为含站点币种，保持启用。 */
@Service
class RouteSiteService implements PaymentRouteSiteApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ProviderRouteMapper routes;
    private final PaySupport s;

    RouteSiteService(ProviderRouteMapper routes, PaySupport s) {
        this.routes = routes;
        this.s = s;
    }

    @Override
    @Transactional
    public List<RouteChange> alignToCurrency(String currency) {
        List<RouteChange> out = new ArrayList<>();
        for (ProviderRouteMapper.RouteState r : routes.all()) {
            boolean target = covers(r.conditions, currency);
            boolean current = r.enabled != null && r.enabled == 1;
            if (target != current) {
                routes.setEnabled(r.id, target ? 1 : 0, s.nowUtc());
                out.add(new RouteChange(r.id, r.provider, target));
            }
        }
        return out;
    }

    static boolean covers(String conditions, String currency) {
        JsonNode currencies =
                JSON.readTree(conditions == null ? "{}" : conditions).path("currencies");
        if (!currencies.isArray() || currencies.isEmpty()) {
            return true;
        }
        for (JsonNode c : currencies) {
            if (currency.equals(c.asString())) {
                return true;
            }
        }
        return false;
    }
}
