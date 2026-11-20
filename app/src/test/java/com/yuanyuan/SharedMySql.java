package com.yuanyuan;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 测试共用的 MySQL：同一 JVM 只起一个 MySQL 8.4 容器（静态单例，同 {@link OpenSearchTestContainer}），每个测试上下文 / 测试类各拿一个独立的空库
 * {@code shop_<序号>}（门禁提速，platform-spi #97）。
 *
 * <p>{@link #database()} 返回的对象仍是 {@link MySQLContainer}，可照旧作 {@code @ServiceConnection} Bean、{@code @Container} 静态字段或手动
 * {@code start()} / {@code stop()}：{@code start()} 确保共享容器已启动并以 root 建库、授权给测试用户；{@code stop()} 删掉这个库，不停共享容器；
 * {@code getJdbcUrl()} / {@code getUsername()} / {@code getPassword()} 指向共享容器上的这个库。库与库之间互不可见，迁移从空库执行，与每类一个容器时一致；
 * 测试里查元数据都按 {@code DATABASE()} 取当前库，不写死库名。共享容器由 Testcontainers 的 Ryuk 在 JVM 退出后清理，不跨次复用（不用 withReuse，不需要改本机 ~/.testcontainers.properties）。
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

    private final String database = "shop_" + SEQ.incrementAndGet();
    private volatile boolean created;

    private SharedMySql() {
        super(IMAGE);
    }

    /** 共享 MySQL 上的一个新空库（尚未创建，{@code start()} 时创建）。 */
    public static MySQLContainer database() {
        return new SharedMySql();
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
