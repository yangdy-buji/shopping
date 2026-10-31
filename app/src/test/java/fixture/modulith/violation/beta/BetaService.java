package fixture.modulith.violation.beta;

import fixture.modulith.violation.alpha.domain.AlphaSecret;

/** 反例：直接访问 alpha 模块的内部包 domain。 */
public class BetaService {
    String peek() {
        return new AlphaSecret().value();
    }
}
