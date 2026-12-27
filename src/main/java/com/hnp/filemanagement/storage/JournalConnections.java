package com.hnp.filemanagement.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The connections {@link StorageWriteJournal} writes its notes on: a few of their own, beside the application's pool.
 *
 * <p>An upload holds a connection of the pool for as long as its bytes are written, and its note has to be committed
 * apart from it. Taken from the same pool, the second connection was one that could not come: twenty uploads beginning
 * together each held one and waited for another, until the wait ran out and most of them failed (issue 170). From
 * here a note never waits for an upload - only for another note, which takes a millisecond.
 *
 * <p><b>Taken from the pool directly, never through Spring</b> - no {@code JdbcTemplate}: inside a transaction Spring keeps
 * a connection it hands out until the transaction ends, whichever pool it came from. Each upload then held one of the
 * four for as long as its bytes were written, and a fifth large upload waited for one until it failed.
 *
 * <p>Not a {@link DataSource} bean, on purpose: Spring Boot makes the application's pool only while nobody else
 * declares one. A connection is opened when a note first needs it and closed when idle, so an installation nobody
 * uploads to holds none.
 */
@Component
public class JournalConnections {

    static final int SIZE = 4;

    private final HikariDataSource own;
    private final DataSource connections;

    public JournalConnections(DataSource applicationPool, ObjectProvider<MeterRegistry> meters) {
        this.own = beside(applicationPool, meters.getIfAvailable());
        this.connections = own == null ? applicationPool : own;
    }

    /**
     * A connection for one statement, which commits by itself whatever transaction the caller is in. The caller closes
     * it at once.
     */
    Connection open() throws SQLException {
        Connection connection = connections.getConnection();
        if (!connection.getAutoCommit()) {
            connection.setAutoCommit(true);
        }
        return connection;
    }

    /** A small pool to the same database as the application's, or null when that is not a Hikari pool. */
    private static HikariDataSource beside(DataSource applicationPool, MeterRegistry meters) {
        HikariDataSource pool;
        try {
            if (!applicationPool.isWrapperFor(HikariDataSource.class)) {
                return null;
            }
            pool = applicationPool.unwrap(HikariDataSource.class);
        } catch (SQLException e) {
            return null;
        }
        if (pool.getJdbcUrl() == null) {
            return null;
        }
        HikariConfig config = new HikariConfig();
        config.setPoolName("journal");
        config.setJdbcUrl(pool.getJdbcUrl());
        config.setUsername(pool.getUsername());
        config.setPassword(pool.getPassword());
        if (pool.getDriverClassName() != null) {
            config.setDriverClassName(pool.getDriverClassName());
        }
        config.setSchema(pool.getSchema());
        config.setConnectionInitSql(pool.getConnectionInitSql());
        config.setConnectionTimeout(pool.getConnectionTimeout());
        config.setValidationTimeout(pool.getValidationTimeout());
        config.setMaxLifetime(pool.getMaxLifetime());
        pool.getDataSourceProperties().forEach((name, value) -> config.addDataSourceProperty(String.valueOf(name), value));
        config.setMaximumPoolSize(SIZE);
        config.setMinimumIdle(0);
        config.setIdleTimeout(60_000);
        if (meters != null) {
            config.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(meters));
        }
        // The start does not wait for it, nor fail with it: the application's own pool says when the database is down.
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    @PreDestroy
    void close() {
        if (own != null) {
            own.close();
        }
    }
}
