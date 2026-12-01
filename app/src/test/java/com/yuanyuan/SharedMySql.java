package com.yuanyuan;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 测试共用的 MySQL：同一 JVM 只起一个 MySQL 8.4 容器（静态单例，同 {@link OpenSearchTestContainer}），每个测试上下文 / 测试类各拿一个独立的空库
 * {@code shop_<序号>}（门禁提速，platform-spi #97）。
 *
 * <p>{@link #database()} 返回的对象仍是 {@link MySQLContainer}，可照旧作 {@code @ServiceConnection} Bean、{@code @Container} 静态字段或手动
 * {@code start()} / {@code stop()}：{@code start()} 确保共享容器已启动并以 root 建库、授权给测试用户；{@code stop()} 删掉这个库，不停共享容器；
 * {@code getJdbcUrl()} / {@code getUsername()} / {@code getPassword()} 指向共享容器上的这个库。库与库之间互不可见，迁移从空库执行，与每类一个容器时一致；
 * 测试里查元数据都按 {@code DATABASE()} 取当前库，不写死库名。共享容器由 Testcontainers 的 Ryuk 在 JVM 退出后清理，不跨次复用（不用 withReuse，不需要改本机 ~/.testcontainers.properties）。
 *
 * <p>模板库（测试提速，platform-spi #932）：{@link #database()} 给的库不是空库，而是从模板库 {@code shop_template} 复制的——同一 JVM 第一次要库时
 * 在模板库上用 classpath 的 {@code db/migration} 跑一遍 Flyway（与应用上下文的迁移同一批脚本），之后每个库按表 {@code CREATE TABLE … LIKE} +
 * {@code INSERT … SELECT}（含 {@code flyway_schema_history}、AUTO_INCREMENT）复制，约 0.5 秒，替代每个上下文从空库迁移的约 3.4 秒。
 * 上下文里的 Flyway 照常执行：校验通过、没有待执行的迁移。模板库出现表以外的对象（视图、触发器、存储过程、事件）时不复制，退回空库 + 迁移。
 * 要从空库迁移的测试（迁移回填测试、migrate 角色、启动与迁移一致性）用 {@link #emptyDatabase()}；
 * {@code -Dshop.test.mysql.template=false} 关闭模板库（全部退回空库）。
 */
public final class SharedMySql extends MySQLContainer {

    public static final String IMAGE = "mysql:8.4";

    /** 每个上下文一个连接池，前一个上下文在下一个启动后才关闭；留足连接数。 */
    @SuppressWarnings("resource")
    private static final MySQLContainer SERVER = server();

    private static MySQLContainer server() {
        // 数据目录放内存（tmpfs）、关 binlog 与逐事务刷盘：只影响崩溃后的持久性，测试不需要；迁移里的 DDL 快约一倍
        return new MySQLContainer(IMAGE)
                .withDatabaseName("shop")
                .withTmpFs(Map.of("/var/lib/mysql", "rw"))
                .withCommand(
                        "--max-connections=600",
                        "--skip-log-bin",
                        "--innodb-flush-log-at-trx-commit=0",
                        "--sync-binlog=0",
                        "--innodb-doublewrite=OFF")
                // 启动失败重试、就绪等待 2 分钟（platform-spi #388：Colima ssh 端口转发偶发超时）
                .withStartupAttempts(SharedContainers.STARTUP_ATTEMPTS)
                .withStartupTimeout(SharedContainers.STARTUP_TIMEOUT);
    }

    private static final AtomicInteger SEQ = new AtomicInteger();

    static final String TEMPLATE = "shop_template";

    /** 模板库状态：null 未建；true 可复制；false 不可复制（关闭或含表以外的对象），退回空库。 */
    private static Boolean templateUsable;

    private final String database = "shop_" + SEQ.incrementAndGet();
    private final boolean fromTemplate;
    private volatile boolean created;

    private SharedMySql(boolean fromTemplate) {
        super(IMAGE);
        this.fromTemplate = fromTemplate;
    }

    /** 共享 MySQL 上的一个新库，已迁移到最新（从模板库复制；尚未创建，{@code start()} 时创建）。应用上下文的 Flyway 照常校验，不再执行迁移。 */
    public static MySQLContainer database() {
        return new SharedMySql(true);
    }

    /** 共享 MySQL 上的一个新空库（尚未创建，{@code start()} 时创建）：要自己从空库迁移、或按目标版本迁移的测试用。 */
    public static MySQLContainer emptyDatabase() {
        return new SharedMySql(false);
    }

    @Override
    public synchronized void start() {
        if (created) {
            return;
        }
        synchronized (SERVER) {
            if (!SERVER.isRunning()) {
                SERVER.start();
            }
        }
        execAsRoot(
                "CREATE DATABASE `" + database + "`",
                "GRANT ALL ON `" + database + "`.* TO '" + SERVER.getUsername() + "'@'%'");
        if (fromTemplate && templateReady()) {
            cloneTemplate(database);
        }
        created = true;
    }

    @Override
    public synchronized void stop() {
        if (!created) {
            return;
        }
        created = false;
        try {
            // 尽力删库释放空间；有未结束的事务持有元数据锁时不久等，留着库也不影响别的测试
            execAsRoot("SET SESSION lock_wait_timeout = 5", "DROP DATABASE IF EXISTS `" + database + "`");
        } catch (IllegalStateException ignored) {
            // 共享容器已停（JVM 退出中）或删库超时
        }
    }

    @Override
    public void close() {
        stop();
    }

    @Override
    public boolean isRunning() {
        return created && SERVER.isRunning();
    }

    @Override
    public String getJdbcUrl() {
        return SERVER.getJdbcUrl().replaceFirst("/shop(\\?|$)", "/" + database + "$1");
    }

    @Override
    public String getDatabaseName() {
        return database;
    }

    @Override
    public String getUsername() {
        return SERVER.getUsername();
    }

    @Override
    public String getPassword() {
        return SERVER.getPassword();
    }

    @Override
    public String getHost() {
        return SERVER.getHost();
    }

    @Override
    public Integer getMappedPort(int originalPort) {
        return SERVER.getMappedPort(originalPort);
    }

    /** 第一次调用时建模板库并跑迁移；之后返回是否可复制。 */
    private static synchronized boolean templateReady() {
        if (templateUsable == null) {
            templateUsable = buildTemplate();
        }
        return templateUsable;
    }

    private static boolean buildTemplate() {
        if (!Boolean.parseBoolean(System.getProperty("shop.test.mysql.template", "true"))) {
            return false;
        }
        execAsRoot(
                "DROP DATABASE IF EXISTS `" + TEMPLATE + "`",
                "CREATE DATABASE `" + TEMPLATE + "`",
                "GRANT ALL ON `" + TEMPLATE + "`.* TO '" + SERVER.getUsername() + "'@'%'");
        Flyway.configure()
                .dataSource(urlOf(TEMPLATE), SERVER.getUsername(), SERVER.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        try (Connection c = root();
                Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT"
                    + " (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '" + TEMPLATE
                    + "' AND table_type <> 'BASE TABLE')"
                    + " + (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = '" + TEMPLATE + "')"
                    + " + (SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = '" + TEMPLATE + "')"
                    + " + (SELECT COUNT(*) FROM information_schema.events WHERE event_schema = '" + TEMPLATE + "')")) {
                rs.next();
                return rs.getLong(1) == 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("检查模板库失败", e);
        }
    }

    /** 按表复制模板库：结构（含索引、表选项）、数据（不含生成列）、AUTO_INCREMENT。 */
    private static void cloneTemplate(String target) {
        try (Connection c = root();
                Statement s = c.createStatement()) {
            s.execute("SET SESSION information_schema_stats_expiry = 0");
            Map<String, Long> tables = new LinkedHashMap<>();
            try (ResultSet rs = s.executeQuery(
                    "SELECT table_name, auto_increment FROM information_schema.tables WHERE table_schema = '" + TEMPLATE
                            + "' AND table_type = 'BASE TABLE' ORDER BY table_name")) {
                while (rs.next()) {
                    long ai = rs.getLong(2);
                    tables.put(rs.getString(1), rs.wasNull() ? null : ai);
                }
            }
            Map<String, List<String>> columns = new LinkedHashMap<>();
            try (ResultSet rs = s.executeQuery(
                    "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = '" + TEMPLATE
                            + "' AND extra NOT LIKE '%GENERATED%' ORDER BY table_name, ordinal_position")) {
                while (rs.next()) {
                    columns.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add("`" + rs.getString(2) + "`");
                }
            }
            StringBuilder sql = new StringBuilder("SET SESSION foreign_key_checks = 0; SET SESSION unique_checks = 0;");
            for (Map.Entry<String, Long> t : tables.entrySet()) {
                String src = "`" + TEMPLATE + "`.`" + t.getKey() + "`";
                String dst = "`" + target + "`.`" + t.getKey() + "`";
                String cols = String.join(", ", columns.getOrDefault(t.getKey(), List.of()));
                sql.append("CREATE TABLE ")
                        .append(dst)
                        .append(" LIKE ")
                        .append(src)
                        .append(';');
                if (!cols.isEmpty()) {
                    sql.append("INSERT INTO ")
                            .append(dst)
                            .append(" (")
                            .append(cols)
                            .append(") SELECT ")
                            .append(cols)
                            .append(" FROM ")
                            .append(src)
                            .append(';');
                }
                if (t.getValue() != null && t.getValue() > 1) {
                    sql.append("ALTER TABLE ")
                            .append(dst)
                            .append(" AUTO_INCREMENT = ")
                            .append(t.getValue())
                            .append(';');
                }
            }
            s.execute(sql.toString());
        } catch (SQLException e) {
            throw new IllegalStateException("从模板库复制 " + target + " 失败", e);
        }
    }

    private static String urlOf(String db) {
        return SERVER.getJdbcUrl().replaceFirst("/shop(\\?|$)", "/" + db + "$1");
    }

    /** root 连接（允许一次执行多条语句，复制模板时减少往返）。 */
    private static Connection root() throws SQLException {
        String url = SERVER.getJdbcUrl();
        return DriverManager.getConnection(
                url + (url.contains("?") ? "&" : "?") + "allowMultiQueries=true", "root", SERVER.getPassword());
    }

    private static void execAsRoot(String... sqls) {
        String url = SERVER.getJdbcUrl();
        // MySQLContainer 把 root 密码设为测试用户的密码
        try (Connection c = DriverManager.getConnection(url, "root", SERVER.getPassword());
                Statement s = c.createStatement()) {
            for (String sql : sqls) {
                s.execute(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("共享 MySQL 执行失败：" + String.join("; ", sqls), e);
        }
    }
}
