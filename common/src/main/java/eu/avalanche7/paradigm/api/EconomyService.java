package eu.avalanche7.paradigm.api;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Asynchronous access to the currency of this server. Callers must never wait on the server thread. */
public interface EconomyService {
    enum Status {
        SUCCESS, INVALID_AMOUNT, INSUFFICIENT_FUNDS, BALANCE_LIMIT, ACCOUNT_NOT_FOUND,
        SELF_TRANSFER, PAYMENTS_DISABLED, OFFLINE_RECIPIENT, INVALID_CONTEXT, NOT_AUTHORIZED,
        FEATURE_DISABLED, MODULE_DISABLED, PRECISION_MISMATCH,
        STORAGE_ERROR, OUTCOME_UNKNOWN
    }

    /** Source identifies the integration. Actor identifies who authorized the operation. Reason is optional. */
    record Context(String source, String actor, String reason) {
        public Context {
            source = validate(source, 64);
            actor = validate(actor, 128);
            if (reason != null) reason = validate(reason, 512);
        }

        private static String validate(String value, int limit) {
            if (value == null || value.isBlank() || value.length() > limit
                    || value.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid economy transaction context");
            }
            return value.trim();
        }
    }

    /** Balances use exact major units. For a transfer, balance is the sender's balance. */
    record Result(Status status, BigDecimal balance, BigDecimal recipientBalance, Long transactionId) {
        public boolean successful() { return status == Status.SUCCESS; }
    }

    record Funds(Status status, boolean sufficient) {}

    /** Reports module activation. An active module can still encounter storage or configuration errors. */
    default boolean available() { return false; }

    default CompletionStage<Result> getBalance(UUID player) { return unavailable(); }

    /** Checks a snapshot. It never reserves funds. Use withdraw to spend atomically. */
    default CompletionStage<Funds> has(UUID player, BigDecimal amount) {
        return CompletableFuture.completedFuture(new Funds(Status.MODULE_DISABLED, false));
    }

    default CompletionStage<Result> deposit(UUID player, BigDecimal amount, Context context) { return unavailable(); }
    default CompletionStage<Result> withdraw(UUID player, BigDecimal amount, Context context) { return unavailable(); }
    default CompletionStage<Result> setBalance(UUID player, BigDecimal amount, Context context) { return unavailable(); }
    default CompletionStage<Result> transfer(UUID sender, UUID recipient, BigDecimal amount, Context context) { return unavailable(); }

    private static CompletionStage<Result> unavailable() {
        return CompletableFuture.completedFuture(new Result(Status.MODULE_DISABLED, null, null, null));
    }
}
