package fixture.arch.trade.domain;

/** 夹具：domain 引用了 infrastructure（违反“domain 不得依赖 application / infrastructure”，全局 review 2026-12-19 Q-03）。 */
public class LayerViolatingRule {

    public Object persistence() {
        return new fixture.arch.trade.infrastructure.LayerFixtureStore();
    }
}
