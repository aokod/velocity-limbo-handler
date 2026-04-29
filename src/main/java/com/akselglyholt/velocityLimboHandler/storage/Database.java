package com.akselglyholt.velocityLimboHandler.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Thin JDBC + HikariCP wrapper. Supports H2 (default, embedded) and MySQL/MariaDB.
 */
public final class Database implements AutoCloseable {
    public enum Type {
        H2,
        MYSQL;

        public static Type from(String raw) {
            if (raw == null) return H2;
            String normalised = raw.trim().toLowerCase(Locale.ROOT);
            return switch (normalised) {
                case "mysql", "mariadb" -> MYSQL;
                default -> H2;
            };
        }
    }

    public record Settings(
            Type type,
            Path h2FilePath,
            String mysqlHost,
            int mysqlPort,
            String mysqlDatabase,
            String mysqlUser,
            String mysqlPassword,
            int poolSize
    ) {}

    private final Settings settings;
    private final Logger logger;
    private final HikariDataSource dataSource;

    public Database(Settings settings, Logger logger) {
        this.settings = settings;
        this.logger = logger;
        this.dataSource = buildDataSource();
        try {
            migrate();
        } catch (SQLException | IOException exception) {
            throw new IllegalStateException("Failed to run database migrations", exception);
        }
    }

    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public Type getType() {
        return settings.type();
    }

    private HikariDataSource buildDataSource() {
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("VLH-Auth");
        hikari.setMaximumPoolSize(Math.max(2, settings.poolSize()));
        hikari.setMinimumIdle(Math.min(2, hikari.getMaximumPoolSize()));
        hikari.setConnectionTimeout(5_000);
        hikari.setValidationTimeout(3_000);
        hikari.setLeakDetectionThreshold(30_000);

        switch (settings.type()) {
            case H2 -> {
                Path path = settings.h2FilePath().toAbsolutePath();
                try {
                    Files.createDirectories(path.getParent());
                } catch (IOException ioException) {
                    throw new IllegalStateException("Could not create H2 database directory", ioException);
                }
                String base = path.toString();
                if (base.endsWith(".mv.db")) {
                    base = base.substring(0, base.length() - ".mv.db".length());
                }
                hikari.setDriverClassName("org.h2.Driver");
                hikari.setJdbcUrl("jdbc:h2:file:" + base + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=TRUE");
                hikari.setUsername("sa");
                hikari.setPassword("");
            }
            case MYSQL -> {
                hikari.setDriverClassName("com.mysql.cj.jdbc.Driver");
                hikari.setJdbcUrl("jdbc:mysql://" + settings.mysqlHost() + ":" + settings.mysqlPort()
                        + "/" + settings.mysqlDatabase()
                        + "?useUnicode=true&characterEncoding=utf8mb4&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC");
                hikari.setUsername(settings.mysqlUser());
                hikari.setPassword(settings.mysqlPassword());
                hikari.addDataSourceProperty("cachePrepStmts", "true");
                hikari.addDataSourceProperty("prepStmtCacheSize", "250");
                hikari.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
                hikari.addDataSourceProperty("useServerPrepStmts", "true");
            }
        }

        return new HikariDataSource(hikari);
    }

    private void migrate() throws SQLException, IOException {
        List<String> statements = loadMigrationStatements("/migrations/V1__init.sql");

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            for (String raw : statements) {
                String statementSql = raw.trim();
                if (statementSql.isEmpty()) continue;

                try (Statement statement = connection.createStatement()) {
                    statement.execute(statementSql);
                } catch (SQLException exception) {
                    if (isIgnorable(exception)) {
                        continue;
                    }
                    connection.rollback();
                    throw exception;
                }
            }
            try (Statement statement = connection.createStatement()) {
                int current = 1;
                statement.executeUpdate("DELETE FROM schema_version WHERE version = " + current);
                String insert = "INSERT INTO schema_version (version, applied_at) VALUES ("
                        + current + ", '" + Timestamp.from(Instant.now()) + "')";
                statement.executeUpdate(insert);
            } catch (SQLException exception) {
                if (!isIgnorable(exception)) {
                    connection.rollback();
                    throw exception;
                }
            }
            connection.commit();
        }

        logger.info("Database migrations complete on " + settings.type());
    }

    private static boolean isIgnorable(SQLException exception) {
        String message = exception.getMessage();
        if (message == null) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        // H2 / MySQL both say something resembling "already exists" on idempotent failures.
        return lower.contains("already exists") || lower.contains("duplicate key name");
    }

    private static List<String> loadMigrationStatements(String resource) throws IOException {
        List<String> statements = new ArrayList<>();
        try (InputStream stream = Database.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IOException("Missing migration resource: " + resource);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                StringBuilder current = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    String stripped = line.trim();
                    if (stripped.startsWith("--") || stripped.isEmpty()) continue;
                    current.append(line).append('\n');
                    if (stripped.endsWith(";")) {
                        String rendered = current.toString();
                        int lastSemi = rendered.lastIndexOf(';');
                        if (lastSemi >= 0) {
                            statements.add(rendered.substring(0, lastSemi));
                        }
                        current.setLength(0);
                    }
                }
                if (current.length() > 0) {
                    statements.add(current.toString());
                }
            }
        }
        return statements;
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
