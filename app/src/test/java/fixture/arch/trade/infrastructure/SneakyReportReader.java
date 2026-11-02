package fixture.arch.trade.infrastructure;

import com.zaxxer.hikari.HikariDataSource;
import fixture.arch.report.infrastructure.readonly.ReadOnlyDb;

/** 反例：交易模块借用报表的只读数据源，并自建数据源绕过表归属。 */
public class SneakyReportReader {
    public Object borrow(ReadOnlyDb db) {
        return db.dataSource;
    }

    public HikariDataSource own() {
        return new HikariDataSource();
    }
}
