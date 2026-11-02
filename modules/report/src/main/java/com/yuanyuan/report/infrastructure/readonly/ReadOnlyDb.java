package com.yuanyuan.report.infrastructure.readonly;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 报表模块的独立只读数据源（用户决定 #4：只给 report 模块开跨模块只读例外；变更 iteration-4 #20）。
 *
 * <ul>
 *   <li>连接参数 shop.report.readonly-datasource.url / username / password（环境变量 REPORT_DB_URL / REPORT_DB_USERNAME / REPORT_DB_PASSWORD）
 *       指向同库的只读账号（只授 SELECT）；为空时复用主数据源的连接参数（dev / test），但连接一律 setReadOnly(true)——MySQL 驱动据此执行
 *       SET SESSION TRANSACTION READ ONLY，任何写语句被服务端拒绝。
 *   <li>不注册为 DataSource Bean（不影响主数据源自动配置、事务管理器与 MyBatis），只经 {@link #jdbc()} 在本包内使用；
 *       本类所在的 readonly 包是 report 模块内部包，其他模块不可依赖（Modulith verify），ArchUnit 规则另限定只有本包能创建数据源。
 *   <li>连接池懒初始化（首个查询时建连），migrate 角色不建连；池小（默认 3）、空闲连接回收到 0，查询超时 60 秒。
 * </ul>
 * 跨模块表只能在本包内以 SELECT 访问，并登记在 db/readonly-exceptions.yml（scripts/check-table-owners.py 校验）。
 */
@Component
public class ReadOnlyDb implements DisposableBean {

    static final String POOL_NAME = "report-readonly";

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    @Autowired
    ReadOnlyDb(
            ObjectProvider<JdbcConnectionDetails> main,
            @Value("${shop.report.readonly-datasource.url:}") String url,
            @Value("${shop.report.readonly-datasource.username:}") String username,
            @Value("${shop.report.readonly-datasource.password:}") String password,
            @Value("${shop.report.readonly-datasource.pool-size:3}") int poolSize) {
        this(config(main.getIfAvailable(), url, username, password, poolSize));
    }

    ReadOnlyDb(HikariConfig config) {
        HikariDataSource ds = new HikariDataSource();
        config.copyStateTo(ds);
        this.dataSource = ds;
        this.jdbc = JdbcClient.create(ds);
    }

    static HikariConfig config(JdbcConnectionDetails main, String url, String username, String password, int poolSize) {
        HikariConfig c = new HikariConfig();
        boolean own = url != null && !url.isBlank();
        if (!own && main == null) {
            throw new IllegalStateException("report read-only datasource: no URL configured and no main datasource");
        }
        c.setJdbcUrl(own ? url : main.getJdbcUrl());
        c.setUsername(own ? username : main.getUsername());
        c.setPassword(own ? password : main.getPassword());
        c.setPoolName(POOL_NAME);
        c.setReadOnly(true);
        c.setAutoCommit(true);
        c.setMaximumPoolSize(Math.max(1, poolSize));
        c.setMinimumIdle(0);
        c.setIdleTimeout(60_000);
        c.setConnectionTimeout(3_000);
        c.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        // 只对 SELECT 生效的服务端超时（MySQL max_execution_time，毫秒）
        c.setConnectionInitSql("SET SESSION max_execution_time = 60000");
        return c;
    }

    /** 只读查询入口（仅本包使用；“写操作在只读连接上失败”的集成测试在同名包下调用）。 */
    JdbcClient jdbc() {
        return jdbc;
    }

    /** 底层连接池（仅本包与同名包下的测试使用，用于断言连接只读）。 */
    HikariDataSource dataSource() {
        return dataSource;
    }

    @Override
    public void destroy() {
        dataSource.close();
    }
}
