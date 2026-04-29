package com.akselglyholt.velocityLimboHandler.storage;

import com.akselglyholt.velocityLimboHandler.storage.model.Account;
import com.akselglyholt.velocityLimboHandler.storage.model.AuditEvent;
import com.akselglyholt.velocityLimboHandler.storage.model.TrustedSession;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * JDBC repository for the auth subsystem.
 * All public methods throw {@link DataAccessException} on SQL errors so callers can propagate a single, uniform type.
 */
public final class AccountRepository {
    public static final class DataAccessException extends RuntimeException {
        public DataAccessException(String message, Throwable cause) { super(message, cause); }
    }

    private final Database database;

    public AccountRepository(Database database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    // ---------------------------------------------------------------------- Accounts

    public Optional<Account> findByUuid(UUID uuid) {
        return queryOne("SELECT " + ACCOUNT_COLUMNS + " FROM accounts WHERE uuid = ?",
                statement -> statement.setString(1, uuid.toString()),
                AccountRepository::mapAccount);
    }

    public Optional<Account> findByUsername(String username) {
        return queryOne("SELECT " + ACCOUNT_COLUMNS + " FROM accounts WHERE username_lower = ?",
                statement -> statement.setString(1, username.toLowerCase(Locale.ROOT)),
                AccountRepository::mapAccount);
    }

    public boolean usernameExists(String username) {
        return findByUsername(username).isPresent();
    }

    public Account insert(Account account) {
        String sql = "INSERT INTO accounts (uuid, username, username_lower, premium, password_hash, email, "
                + "totp_secret, created_at, updated_at, last_login_at, last_ip, last_server) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        execute(sql, statement -> {
            statement.setString(1, account.uuid().toString());
            statement.setString(2, account.username());
            statement.setString(3, account.username().toLowerCase(Locale.ROOT));
            statement.setBoolean(4, account.premium());
            setNullableString(statement, 5, account.passwordHash());
            setNullableString(statement, 6, account.email());
            setNullableString(statement, 7, account.totpSecret());
            statement.setTimestamp(8, Timestamp.from(account.createdAt()));
            statement.setTimestamp(9, Timestamp.from(account.updatedAt()));
            setNullableTimestamp(statement, 10, account.lastLoginAt());
            setNullableString(statement, 11, account.lastIp());
            setNullableString(statement, 12, account.lastServer());
        });
        return account;
    }

    public void updatePassword(UUID uuid, String passwordHash) {
        execute("UPDATE accounts SET password_hash = ?, updated_at = ? WHERE uuid = ?", statement -> {
            statement.setString(1, passwordHash);
            statement.setTimestamp(2, Timestamp.from(Instant.now()));
            statement.setString(3, uuid.toString());
        });
    }

    public void updateEmail(UUID uuid, String email) {
        execute("UPDATE accounts SET email = ?, updated_at = ? WHERE uuid = ?", statement -> {
            setNullableString(statement, 1, email);
            statement.setTimestamp(2, Timestamp.from(Instant.now()));
            statement.setString(3, uuid.toString());
        });
    }

    public void updateTotpSecret(UUID uuid, String totpSecret) {
        execute("UPDATE accounts SET totp_secret = ?, updated_at = ? WHERE uuid = ?", statement -> {
            setNullableString(statement, 1, totpSecret);
            statement.setTimestamp(2, Timestamp.from(Instant.now()));
            statement.setString(3, uuid.toString());
        });
    }

    public void updateUsername(UUID uuid, String username) {
        execute("UPDATE accounts SET username = ?, username_lower = ?, updated_at = ? WHERE uuid = ?", statement -> {
            statement.setString(1, username);
            statement.setString(2, username.toLowerCase(Locale.ROOT));
            statement.setTimestamp(3, Timestamp.from(Instant.now()));
            statement.setString(4, uuid.toString());
        });
    }

    public void recordLogin(UUID uuid, String ip, String server) {
        execute("UPDATE accounts SET last_login_at = ?, last_ip = ?, last_server = ?, updated_at = ? WHERE uuid = ?",
                statement -> {
                    Timestamp now = Timestamp.from(Instant.now());
                    statement.setTimestamp(1, now);
                    setNullableString(statement, 2, ip);
                    setNullableString(statement, 3, server);
                    statement.setTimestamp(4, now);
                    statement.setString(5, uuid.toString());
                });
    }

    public void deleteAccount(UUID uuid) {
        execute("DELETE FROM accounts WHERE uuid = ?",
                statement -> statement.setString(1, uuid.toString()));
    }

    public void recordLastServer(UUID uuid, String server) {
        execute("UPDATE accounts SET last_server = ?, updated_at = ? WHERE uuid = ?", statement -> {
            setNullableString(statement, 1, server);
            statement.setTimestamp(2, Timestamp.from(Instant.now()));
            statement.setString(3, uuid.toString());
        });
    }

    // ---------------------------------------------------------------------- Trusted sessions

    public Optional<TrustedSession> findTrustedSession(UUID accountUuid, String ip, String cookieHash) {
        String sql;
        if (cookieHash == null) {
            sql = "SELECT id, account_uuid, ip, eagler_cookie_hash, created_at, expires_at "
                    + "FROM trusted_sessions WHERE account_uuid = ? AND ip = ? AND expires_at > ? "
                    + "ORDER BY expires_at DESC LIMIT 1";
            return queryOne(sql, statement -> {
                statement.setString(1, accountUuid.toString());
                statement.setString(2, ip);
                statement.setTimestamp(3, Timestamp.from(Instant.now()));
            }, AccountRepository::mapSession);
        }
        sql = "SELECT id, account_uuid, ip, eagler_cookie_hash, created_at, expires_at "
                + "FROM trusted_sessions WHERE account_uuid = ? AND ip = ? "
                + "AND (eagler_cookie_hash = ? OR eagler_cookie_hash IS NULL) AND expires_at > ? "
                + "ORDER BY expires_at DESC LIMIT 1";
        return queryOne(sql, statement -> {
            statement.setString(1, accountUuid.toString());
            statement.setString(2, ip);
            statement.setString(3, cookieHash);
            statement.setTimestamp(4, Timestamp.from(Instant.now()));
        }, AccountRepository::mapSession);
    }

    public void insertTrustedSession(UUID accountUuid, String ip, String cookieHash, Instant expiresAt) {
        execute("INSERT INTO trusted_sessions (account_uuid, ip, eagler_cookie_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, ?, ?)", statement -> {
            statement.setString(1, accountUuid.toString());
            statement.setString(2, ip);
            setNullableString(statement, 3, cookieHash);
            statement.setTimestamp(4, Timestamp.from(Instant.now()));
            statement.setTimestamp(5, Timestamp.from(expiresAt));
        });
    }

    public void invalidateTrustedSessions(UUID accountUuid) {
        execute("DELETE FROM trusted_sessions WHERE account_uuid = ?",
                statement -> statement.setString(1, accountUuid.toString()));
    }

    public int pruneExpiredTrustedSessions() {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM trusted_sessions WHERE expires_at <= ?")) {
            statement.setTimestamp(1, Timestamp.from(Instant.now()));
            return statement.executeUpdate();
        } catch (SQLException exception) {
            throw new DataAccessException("prune expired sessions failed", exception);
        }
    }

    // ---------------------------------------------------------------------- Reserved names

    public boolean isReserved(String nameLower) {
        return queryOne("SELECT 1 FROM reserved_names WHERE name_lower = ?",
                statement -> statement.setString(1, nameLower.toLowerCase(Locale.ROOT)),
                resultSet -> Boolean.TRUE).isPresent();
    }

    public void reserveName(String nameLower, String reason) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO reserved_names (name_lower, reason, created_at) VALUES (?, ?, ?)")) {
            statement.setString(1, nameLower.toLowerCase(Locale.ROOT));
            statement.setString(2, reason);
            statement.setTimestamp(3, Timestamp.from(Instant.now()));
            statement.executeUpdate();
        } catch (SQLException exception) {
            // Duplicate is fine, anything else is real.
            if (exception.getMessage() == null
                    || !exception.getMessage().toLowerCase(Locale.ROOT).contains("duplicate")) {
                throw new DataAccessException("reserve name failed", exception);
            }
        }
    }

    // ---------------------------------------------------------------------- Audit

    public void logAudit(AuditEvent event, UUID accountUuid, String username,
                         String ip, String client, String detail) {
        execute("INSERT INTO login_audit (account_uuid, username, event, ip, client, detail, at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", statement -> {
            if (accountUuid != null) {
                statement.setString(1, accountUuid.toString());
            } else {
                statement.setNull(1, Types.VARCHAR);
            }
            setNullableString(statement, 2, username);
            statement.setString(3, event.storageKey());
            setNullableString(statement, 4, ip);
            setNullableString(statement, 5, client);
            setNullableString(statement, 6, detail);
            statement.setTimestamp(7, Timestamp.from(Instant.now()));
        });
    }

    public int countRecentFailures(UUID accountUuid, Instant since) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM login_audit WHERE account_uuid = ? AND event = ? AND at >= ?")) {
            statement.setString(1, accountUuid.toString());
            statement.setString(2, AuditEvent.LOGIN_FAIL.storageKey());
            statement.setTimestamp(3, Timestamp.from(since));
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException exception) {
            throw new DataAccessException("countRecentFailures failed", exception);
        }
    }

    // ---------------------------------------------------------------------- helpers

    private static final String ACCOUNT_COLUMNS =
            "uuid, username, premium, password_hash, email, totp_secret, created_at, updated_at, "
                    + "last_login_at, last_ip, last_server";

    @FunctionalInterface
    private interface StatementBinder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    @FunctionalInterface
    private interface ResultMapper<T> {
        T map(ResultSet resultSet) throws SQLException;
    }

    private <T> Optional<T> queryOne(String sql, StatementBinder binder, ResultMapper<T> mapper) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? Optional.ofNullable(mapper.map(resultSet)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new DataAccessException("query failed: " + sql, exception);
        }
    }

    private void execute(String sql, StatementBinder binder) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            binder.bind(statement);
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new DataAccessException("update failed: " + sql, exception);
        }
    }

    private static Account mapAccount(ResultSet rs) throws SQLException {
        return new Account(
                UUID.fromString(rs.getString("uuid")),
                rs.getString("username"),
                rs.getBoolean("premium"),
                rs.getString("password_hash"),
                rs.getString("email"),
                rs.getString("totp_secret"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("last_login_at") != null ? rs.getTimestamp("last_login_at").toInstant() : null,
                rs.getString("last_ip"),
                rs.getString("last_server")
        );
    }

    private static TrustedSession mapSession(ResultSet rs) throws SQLException {
        return new TrustedSession(
                rs.getLong("id"),
                UUID.fromString(rs.getString("account_uuid")),
                rs.getString("ip"),
                rs.getString("eagler_cookie_hash"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()
        );
    }

    private static void setNullableString(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private static void setNullableTimestamp(PreparedStatement statement, int index, Instant value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.TIMESTAMP);
        } else {
            statement.setTimestamp(index, Timestamp.from(value));
        }
    }
}
