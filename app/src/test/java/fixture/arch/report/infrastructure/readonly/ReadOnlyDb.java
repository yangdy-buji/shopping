package fixture.arch.report.infrastructure.readonly;

import com.zaxxer.hikari.HikariDataSource;

/** 正例：报表模块只读包创建只读数据源（允许）。 */
public class ReadOnlyDb {
    public final HikariDataSource dataSource = new HikariDataSource();
}
