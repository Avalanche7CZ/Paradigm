package eu.avalanche7.paradigm.modules.economy;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import eu.avalanche7.paradigm.api.EconomyService.Context;
import eu.avalanche7.paradigm.api.EconomyService.Status;
import eu.avalanche7.paradigm.storage.StorageCompatibilityException;
import eu.avalanche7.paradigm.storage.identity.StorageContext;
import eu.avalanche7.paradigm.storage.sql.SqlExecutor;

public final class SqlEconomyRepository {
    private static final String SCOPE = "network_id = ? AND server_id = ?";
    private static final Context INITIAL = new Context("economy", "system", null);
    private final SqlExecutor sql;
    private final StorageContext scope;
    private final boolean mysql;
    private volatile boolean schemaVerified;

    public SqlEconomyRepository(SqlExecutor sql, StorageContext scope) {
        this.sql = sql;
        this.scope = scope;
        this.mysql = "mysql".equals(sql.dialectName());
    }

    private void verifySchema() {
        if (!mysql || schemaVerified) return;
        boolean transactional = sql.query("""
                SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE() AND ENGINE = 'InnoDB'
                    AND TABLE_NAME IN ('economy_currencies', 'economy_accounts', 'economy_transactions')
                """, null, rs -> rs.next() && rs.getInt(1) == 3);
        if (!transactional) throw new StorageCompatibilityException("Economy tables must use InnoDB.");
        schemaVerified = true;
    }

    enum Kind { INITIAL_BALANCE, TRANSFER, DEPOSIT, WITHDRAW, SET, RESET }
    record Standing(UUID player, long balance) {}
    record Transaction(long id, Kind kind, UUID sender, UUID recipient, long amount,
                       Long senderAfter, Long recipientAfter, Context context, long time) {
        long balanceFor(UUID player) { return player.equals(sender) ? senderAfter : recipientAfter; }
    }

    record Change(long balance, Long recipientBalance, Long transactionId) {}

    static final class Rejected extends RuntimeException {
        final Status status;
        Rejected(Status status) {
            super(status.name(), null, false, false);
            this.status = status;
        }
    }

    private record Entry(Kind kind, UUID sender, UUID recipient, long amount, Long senderBefore,
                         Long senderAfter, Long recipientBefore, Long recipientAfter, Context context) {}

    long balance(UUID player, EconomyConfig config, BooleanSupplier active) {
        return write(config, active, () -> account(player, config));
    }

    Change mutate(Kind kind, UUID player, UUID recipient, long amount, Context context,
                  EconomyConfig config, BooleanSupplier active) {
        return write(config, active, () -> {
            if (player == null || (kind == Kind.TRANSFER && recipient == null)) throw new Rejected(Status.ACCOUNT_NOT_FOUND);
            if (kind == Kind.TRANSFER && player.equals(recipient)) throw new Rejected(Status.SELF_TRANSFER);
            if (amount < 0 || (amount == 0 && kind != Kind.SET && kind != Kind.RESET)) {
                throw new Rejected(Status.INVALID_AMOUNT);
            }
            if (kind == Kind.TRANSFER) {
                if (!config.paymentsEnabled()) throw new Rejected(Status.PAYMENTS_DISABLED);
                if (amount < config.minimumPayment()) throw new Rejected(Status.INVALID_AMOUNT);
            }
            if (kind != Kind.WITHDRAW && amount > config.maximumBalance()) throw new Rejected(Status.BALANCE_LIMIT);
            long before = account(player, config);
            return switch (kind) {
                case TRANSFER -> {
                    long debited = debit(before, amount);
                    long recipientBefore = account(recipient, config);
                    long credited = credit(recipientBefore, amount, config.maximumBalance());
                    update(player, debited);
                    update(recipient, credited);
                    yield new Change(debited, credited, log(new Entry(kind, player, recipient, amount,
                            before, debited, recipientBefore, credited, context)));
                }
                case WITHDRAW -> {
                    long after = debit(before, amount);
                    update(player, after);
                    yield new Change(after, null, log(new Entry(kind, player, null, amount,
                            before, after, null, null, context)));
                }
                case DEPOSIT, SET, RESET -> {
                    long after = switch (kind) {
                        case DEPOSIT -> credit(before, amount, config.maximumBalance());
                        case SET -> amount;
                        default -> config.startingBalance();
                    };
                    update(player, after);
                    long delta = after - before;
                    yield new Change(after, null, log(new Entry(kind, null, player, delta,
                            null, null, before, after, context)));
                }
                case INITIAL_BALANCE -> throw new IllegalArgumentException("Account initialization is internal");
            };
        });
    }

    List<Standing> leaderboard(int page, EconomyConfig config, BooleanSupplier active) {
        return write(config, active, () -> sql.query(
                "SELECT player_uuid, balance FROM economy_accounts WHERE " + SCOPE
                        + " ORDER BY balance DESC, player_uuid DESC LIMIT ? OFFSET ?", ps -> {
                    bindScope(ps);
                    bindPage(ps, 3, page, config.leaderboardPageSize());
                }, rs -> {
                    List<Standing> result = new ArrayList<>();
                    while (rs.next()) result.add(new Standing(uuid(rs.getString(1)), rs.getLong(2)));
                    return result;
                }));
    }

    List<Transaction> history(UUID player, int page, EconomyConfig config, BooleanSupplier active) {
        return write(config, active, () -> {
            account(player, config);
            // Bound each matching index scan before merging the two streams. A transaction cannot include
            // the same account on both sides.
            int size = config.historyPageSize();
            long offset = ((long) page - 1) * size;
            String selection = "SELECT id, transaction_type, sender_uuid, recipient_uuid, amount,"
                    + " sender_balance_after, recipient_balance_after, actor, source, reason, created_at_ms"
                    + " FROM economy_transactions WHERE " + SCOPE;
            return sql.query("SELECT * FROM (" + selection
                    + " AND sender_uuid = ? ORDER BY id DESC LIMIT ?) outgoing UNION ALL SELECT * FROM ("
                    + selection + " AND recipient_uuid = ? ORDER BY id DESC LIMIT ?) incoming"
                    + " ORDER BY id DESC LIMIT ? OFFSET ?", ps -> {
                bindScope(ps);
                ps.setString(3, player.toString());
                ps.setLong(4, offset + size);
                ps.setString(5, scope.networkId());
                ps.setString(6, scope.serverId());
                ps.setString(7, player.toString());
                ps.setLong(8, offset + size);
                bindPage(ps, 9, page, size);
            }, rs -> {
                List<Transaction> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(new Transaction(rs.getLong(1), Kind.valueOf(rs.getString(2)),
                            uuid(rs.getString(3)), uuid(rs.getString(4)), rs.getLong(5),
                            nullableLong(rs, 6), nullableLong(rs, 7),
                            new Context(rs.getString(9), rs.getString(8), rs.getString(10)), rs.getLong(11)));
                }
                return result;
            });
        });
    }

    private <T> T write(EconomyConfig config, BooleanSupplier active, Supplier<T> work) {
        requireActive(active);
        verifySchema();
        return sql.transaction(() -> {
            requireActive(active);
            // First statement acquires SQLite's write reservation. On InnoDB the scope row
            // serializes mutations across JVMs using the same economy, including account creation.
            String upsert = mysql ? " ON DUPLICATE KEY UPDATE decimal_places = economy_currencies.decimal_places"
                    : " ON CONFLICT(network_id, server_id) DO NOTHING";
            sql.update("INSERT INTO economy_currencies (network_id, server_id, decimal_places) VALUES (?, ?, ?)" + upsert,
                    ps -> {
                        bindScope(ps);
                        ps.setInt(3, config.currency().decimalPlaces());
                    });
            int precision = sql.query("SELECT decimal_places FROM economy_currencies WHERE " + SCOPE
                            + (mysql ? " FOR UPDATE" : ""), this::bindScope, rs -> {
                        if (!rs.next()) throw new SQLException("Economy currency record is missing");
                        return rs.getInt(1);
                    });
            requireActive(active);
            if (precision != config.currency().decimalPlaces()) throw new Rejected(Status.PRECISION_MISMATCH);
            T result = work.get();
            requireActive(active);
            return result;
        });
    }

    private long account(UUID player, EconomyConfig config) {
        Long balance = sql.query("SELECT balance FROM economy_accounts WHERE " + SCOPE + " AND player_uuid = ?"
                        + (mysql ? " FOR UPDATE" : ""),
                ps -> bindAccount(ps, player), rs -> rs.next() ? rs.getLong(1) : null);
        if (balance != null) return balance;
        long start = config.startingBalance();
        long now = System.currentTimeMillis();
        sql.update("INSERT INTO economy_accounts (network_id, server_id, player_uuid, balance, created_at_ms, updated_at_ms)"
                + " VALUES (?, ?, ?, ?, ?, ?)", ps -> {
            bindAccount(ps, player);
            ps.setLong(4, start);
            ps.setLong(5, now);
            ps.setLong(6, now);
        });
        log(new Entry(Kind.INITIAL_BALANCE, null, player, start, null, null, null, start, INITIAL));
        return start;
    }

    private void update(UUID player, long value) {
        sql.update("UPDATE economy_accounts SET balance = ?, updated_at_ms = ? WHERE " + SCOPE + " AND player_uuid = ?", ps -> {
            ps.setLong(1, value);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, scope.networkId());
            ps.setString(4, scope.serverId());
            ps.setString(5, player.toString());
        });
    }

    private long log(Entry entry) {
        sql.update("INSERT INTO economy_transactions (network_id, server_id, transaction_type, sender_uuid, recipient_uuid,"
                + " amount, sender_balance_before, sender_balance_after, recipient_balance_before, recipient_balance_after,"
                + " actor, source, reason, created_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
            bindScope(ps);
            ps.setString(3, entry.kind().name());
            ps.setString(4, entry.sender() == null ? null : entry.sender().toString());
            ps.setString(5, entry.recipient() == null ? null : entry.recipient().toString());
            ps.setLong(6, entry.amount());
            setNullableLong(ps, 7, entry.senderBefore());
            setNullableLong(ps, 8, entry.senderAfter());
            setNullableLong(ps, 9, entry.recipientBefore());
            setNullableLong(ps, 10, entry.recipientAfter());
            ps.setString(11, entry.context().actor());
            ps.setString(12, entry.context().source());
            ps.setString(13, entry.context().reason());
            ps.setLong(14, System.currentTimeMillis());
        });
        return sql.query(mysql ? "SELECT LAST_INSERT_ID()" : "SELECT last_insert_rowid()", null, rs -> {
            if (!rs.next()) throw new SQLException("Missing economy transaction ID");
            return rs.getLong(1);
        });
    }

    private void bindScope(PreparedStatement ps) throws SQLException {
        ps.setString(1, scope.networkId());
        ps.setString(2, scope.serverId());
    }

    private void bindAccount(PreparedStatement ps, UUID player) throws SQLException {
        bindScope(ps);
        ps.setString(3, player.toString());
    }

    private static long debit(long balance, long amount) {
        if (amount > balance) throw new Rejected(Status.INSUFFICIENT_FUNDS);
        return balance - amount;
    }

    private static long credit(long balance, long amount, long maximum) {
        if (amount > maximum - balance) throw new Rejected(Status.BALANCE_LIMIT);
        return balance + amount;
    }

    private static UUID uuid(String value) { return value == null ? null : UUID.fromString(value); }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) ps.setNull(index, Types.BIGINT);
        else ps.setLong(index, value);
    }

    private static Long nullableLong(ResultSet rs, int index) throws SQLException {
        long value = rs.getLong(index);
        return rs.wasNull() ? null : value;
    }

    private static void bindPage(PreparedStatement ps, int index, int page, int size) throws SQLException {
        ps.setInt(index, size);
        ps.setLong(index + 1, ((long) page - 1) * size);
    }

    private static void requireActive(BooleanSupplier active) {
        if (!active.getAsBoolean()) throw new Rejected(Status.MODULE_DISABLED);
    }
}
