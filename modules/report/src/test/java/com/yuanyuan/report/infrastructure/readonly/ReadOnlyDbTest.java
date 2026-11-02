package com.yuanyuan.report.infrastructure.readonly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;

/** 只读数据源配置：独立账号优先，缺省复用主数据源参数；连接一律只读、懒初始化。 */
class ReadOnlyDbTest {

    static JdbcConnectionDetails main() {
        return new JdbcConnectionDetails() {
            @Override
            public String getUsername() {
                return "shop";
            }

            @Override
            public String getPassword() {
                return "main-secret";
            }

            @Override
            public String getJdbcUrl() {
                return "jdbc:mysql://db:3306/shop";
            }
        };
    }

    @Test
    void reusesMainConnectionButReadOnly() {
        HikariConfig c = ReadOnlyDb.config(main(), "", null, null, 0);
        assertThat(c.getJdbcUrl()).isEqualTo("jdbc:mysql://db:3306/shop");
        assertThat(c.getUsername()).isEqualTo("shop");
        assertThat(c.isReadOnly()).isTrue();
        assertThat(c.getMaximumPoolSize()).isEqualTo(1);
        assertThat(c.getMinimumIdle()).isZero();
        assertThat(c.getPoolName()).isEqualTo(ReadOnlyDb.POOL_NAME);
    }

    @Test
    void dedicatedReadOnlyAccountWins() {
        HikariConfig c = ReadOnlyDb.config(main(), "jdbc:mysql://replica:3306/shop", "shop_ro", "ro-secret", 3);
        assertThat(c.getJdbcUrl()).isEqualTo("jdbc:mysql://replica:3306/shop");
        assertThat(c.getUsername()).isEqualTo("shop_ro");
        assertThat(c.getMaximumPoolSize()).isEqualTo(3);
        assertThat(c.isReadOnly()).isTrue();
    }

    @Test
    void failsWithoutAnyConnection() {
        assertThatThrownBy(() -> ReadOnlyDb.config(null, null, null, null, 3))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void poolIsLazyAndClosable() {
        ReadOnlyDb db = new ReadOnlyDb(ReadOnlyDb.config(main(), "", null, null, 2));
        assertThat(db.jdbc()).isNotNull();
        assertThat(db.dataSource().isReadOnly()).isTrue();
        db.destroy();
        assertThat(CrossModuleQueries.endOfDay(null)).isNull();
        assertThat(CrossModuleQueries.endOfDay(java.time.LocalDate.of(2026, 12, 10)))
                .isEqualTo(java.time.Instant.parse("2026-12-11T07:59:59.999Z"));
    }
}
