package eu.avalanche7.paradigm.modules.economy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import eu.avalanche7.paradigm.api.EconomyService;
import eu.avalanche7.paradigm.core.Services;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Change;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Kind;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Rejected;
import eu.avalanche7.paradigm.modules.profile.PlayerProfileService;
import eu.avalanche7.paradigm.storage.StorageTransactionException;

public final class ParadigmEconomy implements EconomyService {
    record Target(UUID id, String name) {}
    record Reply<T>(Status status, T value) {}
    record Session(EconomyConfig config) {}

    private final Services services;
    private volatile Session current;

    public ParadigmEconomy(Services services) { this.services = services; }

    void start(EconomyConfig config) { current = new Session(config); }
    void stop() { current = null; }
    Session session() { return current; }

    private boolean active(Session expected) {
        return expected != null && current == expected && !services.isStopping();
    }

    @Override public boolean available() { return active(current); }

    void joined(UUID id, String name) {
        Session session = current;
        submit(session, state -> {
            var economy = repository();
            services.getPlayerProfileService().merge(id.toString(), name, false, 0);
            return economy.balance(id, state.config(), () -> active(state));
        }).thenAccept(result -> {
            if (result.status() == Status.PRECISION_MISMATCH && services.getLogger() != null) {
                services.getLogger().warn("Paradigm Economy: currency decimalPlaces does not match the stored currency for this server.");
            }
        });
    }

    @Override
    public CompletionStage<Result> getBalance(UUID player) {
        return submit(current, session -> {
            known(player);
            return result(session, new Change(repository().balance(player, session.config(), () -> active(session)), null, null));
        }).thenApply(ParadigmEconomy::apiResult);
    }

    @Override
    public CompletionStage<Funds> has(UUID player, BigDecimal amount) {
        return submit(current, session -> {
            long units = units(session.config(), amount);
            known(player);
            return repository().balance(player, session.config(), () -> active(session)) >= units;
        }).thenApply(reply -> new Funds(reply.status(), Boolean.TRUE.equals(reply.value())));
    }

    @Override
    public CompletionStage<Result> deposit(UUID player, BigDecimal amount, Context context) {
        return apiMutation(Kind.DEPOSIT, player, null, amount, context);
    }

    @Override
    public CompletionStage<Result> withdraw(UUID player, BigDecimal amount, Context context) {
        return apiMutation(Kind.WITHDRAW, player, null, amount, context);
    }

    @Override
    public CompletionStage<Result> setBalance(UUID player, BigDecimal amount, Context context) {
        return apiMutation(Kind.SET, player, null, amount, context);
    }

    @Override
    public CompletionStage<Result> transfer(UUID sender, UUID recipient, BigDecimal amount, Context context) {
        return apiMutation(Kind.TRANSFER, sender, recipient, amount, context);
    }

    private CompletionStage<Result> apiMutation(Kind kind, UUID player, UUID recipient, BigDecimal amount, Context context) {
        return submit(current, session -> {
            if (context == null) throw new Rejected(Status.INVALID_CONTEXT);
            long value = mutationUnits(session.config(), kind, amount);
            if (kind == Kind.TRANSFER && player != null && player.equals(recipient)) throw new Rejected(Status.SELF_TRANSFER);
            known(player);
            if (kind == Kind.TRANSFER) {
                known(recipient);
                if (!session.config().allowOfflinePayments()) {
                    authorize(session, () -> {
                        if (services.getPlatformAdapter().getPlayerByUuid(recipient.toString()) == null) {
                            throw new Rejected(Status.OFFLINE_RECIPIENT);
                        }
                    });
                }
            }
            return result(session, change(session, kind, player, recipient, value, context));
        }).thenApply(ParadigmEconomy::apiResult);
    }

    Change change(Session session, Kind kind, UUID player, UUID recipient, long units, Context context) {
        return repository().mutate(kind, player, recipient, units, context, session.config(), () -> active(session));
    }

    long balance(Session session, UUID player) {
        return repository().balance(player, session.config(), () -> active(session));
    }

    List<SqlEconomyRepository.Standing> leaderboard(Session session, int page) {
        if (!session.config().leaderboardEnabled()) throw new Rejected(Status.FEATURE_DISABLED);
        return repository().leaderboard(page, session.config(), () -> active(session));
    }

    List<SqlEconomyRepository.Transaction> history(Session session, UUID player, int page) {
        return repository().history(player, page, session.config(), () -> active(session));
    }

    static long mutationUnits(EconomyConfig config, Kind kind, BigDecimal amount) {
        return kind == Kind.RESET ? config.startingBalance() : units(config, amount);
    }

    private static long units(EconomyConfig config, BigDecimal amount) {
        try {
            return config.units(amount);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new Rejected(Status.INVALID_AMOUNT);
        }
    }

    Target resolveStored(String query) {
        var profiles = services.getPlayerProfileService();
        UUID uuid = PlayerProfileService.parseCanonicalUuid(query);
        var profile = uuid == null ? unique(profiles.matchingNames(query)) : profiles.find(uuid.toString()).orElse(null);
        if (profile == null) throw new Rejected(Status.ACCOUNT_NOT_FOUND);
        UUID id = PlayerProfileService.parseCanonicalUuid(profile.uuid());
        if (id == null) throw new Rejected(Status.ACCOUNT_NOT_FOUND);
        return new Target(id, profile.name() == null || profile.name().isBlank() ? id.toString() : profile.name());
    }

    private static <T> T unique(List<T> matches) { return matches.size() == 1 ? matches.get(0) : null; }

    String storedName(UUID id) {
        return services.getPlayerProfileService().find(id.toString())
                .map(profile -> profile.name()).filter(name -> !name.isBlank()).orElse(id.toString());
    }

    private void known(UUID player) {
        if (player == null || services.getPlayerProfileService().find(player.toString()).isEmpty()) {
            throw new Rejected(Status.ACCOUNT_NOT_FOUND);
        }
    }

    private SqlEconomyRepository repository() {
        return services.getStorageService().economy();
    }

    <T> CompletableFuture<Reply<T>> submit(Session expected, Function<Session, T> operation) {
        if (!active(expected)) return CompletableFuture.completedFuture(new Reply<>(Status.MODULE_DISABLED, null));
        if (services.getStorageService() == null) return CompletableFuture.completedFuture(new Reply<>(Status.STORAGE_ERROR, null));
        return services.getStorageService().submitAcknowledged(() -> {
            if (!active(expected)) throw new Rejected(Status.MODULE_DISABLED);
            return operation.apply(expected);
        }).handle((value, error) -> {
            if (error == null) return new Reply<>(Status.SUCCESS, value);
            while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null) error = error.getCause();
            if (error instanceof Rejected rejected) return new Reply<>(rejected.status, null);
            if (services.getLogger() != null) services.getLogger().warn("Paradigm Economy: SQL operation failed.", error);
            var status = error instanceof StorageTransactionException ? Status.OUTCOME_UNKNOWN : Status.STORAGE_ERROR;
            return new Reply<>(status, null);
        });
    }

    void authorize(Session session, Runnable check) {
        if (!active(session)) throw new Rejected(Status.MODULE_DISABLED);
        // Recheck on the Minecraft thread once the operation has reached the front of the storage queue.
        // Never hold a SQL lock while waiting for the server thread.
        var decision = new CompletableFuture<Void>();
        services.getPlatformAdapter().executeOnServerThread(() -> {
            if (decision.isDone()) return;
            try {
                if (!active(session)) throw new Rejected(Status.MODULE_DISABLED);
                check.run();
                decision.complete(null);
            } catch (RuntimeException failure) {
                decision.completeExceptionally(failure);
            }
        });
        try {
            decision.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new Rejected(Status.MODULE_DISABLED);
        } catch (TimeoutException unavailable) {
            throw new Rejected(active(session) ? Status.NOT_AUTHORIZED : Status.MODULE_DISABLED);
        } catch (ExecutionException unavailable) {
            if (unavailable.getCause() instanceof Rejected rejected) throw rejected;
            throw new Rejected(Status.NOT_AUTHORIZED);
        } finally {
            decision.cancel(false);
        }
    }

    private static Result apiResult(Reply<Result> reply) {
        return reply.status() == Status.SUCCESS ? reply.value() : new Result(reply.status(), null, null, null);
    }

    private static Result result(Session session, Change change) {
        var currency = session.config().currency();
        return new Result(Status.SUCCESS, currency.decimal(change.balance()),
                change.recipientBalance() == null ? null : currency.decimal(change.recipientBalance()), change.transactionId());
    }
}
