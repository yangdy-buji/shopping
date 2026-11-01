package fixture.modulith.legal.beta;

import fixture.modulith.legal.alpha.api.AlphaApi;

/** 正例：只经 alpha 的 api 包访问。 */
public class BetaService {
    private final AlphaApi alpha;

    BetaService(AlphaApi alpha) {
        this.alpha = alpha;
    }

    String greet() {
        return alpha.hello();
    }
}
