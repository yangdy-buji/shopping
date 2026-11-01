package fixture.modulith.matrix.gamma;

import fixture.modulith.matrix.alpha.api.AlphaApi;
import fixture.modulith.matrix.beta.api.BetaApi;

/** 反例：gamma 只允许依赖 alpha，却调用了 beta 的 api。 */
class GammaService {
    AlphaApi alpha;
    BetaApi beta;
}
