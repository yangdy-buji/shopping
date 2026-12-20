package fixture.arch.trade.api;

/** 夹具：api 引用了 infrastructure（违反“api 不得依赖 application / infrastructure”，全局 review 2026-12-19 Q-03）。 */
public interface LayerViolatingContract {

    fixture.arch.trade.infrastructure.LayerFixtureStore store();
}
