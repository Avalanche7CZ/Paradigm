package eu.avalanche7.paradigm.modules.economy;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import eu.avalanche7.paradigm.api.EconomyService.Context;
import eu.avalanche7.paradigm.api.EconomyService.Status;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Kind;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Rejected;
import eu.avalanche7.paradigm.storage.StorageConfig;
import eu.avalanche7.paradigm.storage.StorageException;
import eu.avalanche7.paradigm.storage.identity.ServerIdentityService;
import eu.avalanche7.paradigm.storage.identity.StorageContext;
import eu.avalanche7.paradigm.storage.sql.SqlStorageProvider;
import eu.avalanche7.paradigm.storage.sqlite.SqliteStorageProvider;

class SqlEconomyRepositoryTest {
    @TempDir Path temp;
    final UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000001");
    final UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000002");
    final UUID carol = UUID.fromString("00000000-0000-0000-0000-000000000003");
    static final Context TEST = new Context("test", "admin", "initial integration");

    StorageConfig storageConfig() {
        var config = new StorageConfig();
        config.sqlite.path = temp.resolve("economy.db").toString();
        config.serverId = "economy";
        config.runtimeLibraries.enabled = false;
        return config;
    }

    SqlStorageProvider provider(StorageConfig config) {
        var identity = new ServerIdentityService(null, config);
        var provider = new SqliteStorageProvider(config, new StorageContext(identity.current()), identity, null, null);
        provider.initialize();
        return provider;
    }

    @Test
    void initializesExactlyOnceAcrossConcurrentConnectionsAndRestarts() throws Exception {
        var storage = storageConfig();
        var config = config(250, 1_000, 2, 20);
        try (var first = provider(storage); var second = provider(storage)) {
            var a = first.economy();
            var b = second.economy();
            assertTrue(concurrently(20, index -> (index % 2 == 0 ? a : b).balance(alice, config, () -> true))
                    .stream().allMatch(balance -> balance == 250));
            var history = a.history(alice, 1, config, () -> true);
            assertEquals(1, history.size());
            assertEquals(Kind.INITIAL_BALANCE, history.get(0).kind());
            assertEquals(250, history.get(0).balanceFor(alice));
            a.mutate(Kind.DEPOSIT, alice, null, 50, TEST, config, () -> true);
        }
        try (var restarted = provider(storage)) {
            var repo = restarted.economy();
            var changedStart = config(500, 1_000, 2, 20);
            assertEquals(300, repo.balance(alice, changedStart, () -> true));
            assertEquals(500, repo.balance(bob, changedStart, () -> true));
            assertEquals(2, repo.history(alice, 1, changedStart, () -> true).size());
            assertEquals(Status.PRECISION_MISMATCH,
                    assertThrows(Rejected.class, () -> repo.balance(alice, config(0, 1_000, 0, 20), () -> true)).status);
        }
    }

    @Test
    void depositWithdrawTransferSetAndResetRecordActualChanges() {
        var config = config(100, 1_000, 2, 20);
        try (var provider = provider(storageConfig())) {
            var repo = provider.economy();
            assertEquals(300, repo.mutate(Kind.DEPOSIT, alice, null, 200, TEST, config, () -> true).balance());
            var transfer = repo.mutate(Kind.TRANSFER, alice, bob, 50, TEST, config, () -> true);
            assertEquals(250, transfer.balance());
            assertEquals(150L, transfer.recipientBalance());
            assertEquals(50, repo.mutate(Kind.WITHDRAW, bob, null, 100, TEST, config, () -> true).balance());
            assertEquals(70, repo.mutate(Kind.SET, alice, null, 70, TEST, config, () -> true).balance());
            assertEquals(100, repo.mutate(Kind.RESET, alice, null, 0, TEST, config, () -> true).balance());
            var history = repo.history(alice, 1, config, () -> true);
            assertEquals(List.of(Kind.RESET, Kind.SET, Kind.TRANSFER, Kind.DEPOSIT, Kind.INITIAL_BALANCE),
                    history.stream().map(SqlEconomyRepository.Transaction::kind).toList());
            assertEquals(List.of(30L, -180L, 50L, 200L, 100L), history.stream().map(SqlEconomyRepository.Transaction::amount).toList());
            assertEquals(List.of(100L, 70L, 250L, 300L, 100L), history.stream().map(row -> row.balanceFor(alice)).toList());
            assertEquals(transfer.transactionId(), history.get(2).id());
            assertEquals(TEST, history.get(0).context());
            var bobHistory = repo.history(bob, 1, config, () -> true);
            assertEquals(transfer.transactionId(), bobHistory.get(1).id());
            assertEquals(150, bobHistory.get(1).balanceFor(bob));
        }
    }

    @Test
    void doesNotOverspendOrLoseFundsWhenTwoConnectionsRace() throws Exception {
        var storage = storageConfig();
        var config = config(0, 100, 0, 40);
        try (var first = provider(storage); var second = provider(storage)) {
            var a = first.economy();
            var b = second.economy();
            a.mutate(Kind.SET, alice, null, 50, TEST, config, () -> true);
            var results = concurrently(20, index -> attempt(() -> {
                if (index % 2 == 0) a.mutate(Kind.TRANSFER, alice, bob, 10, TEST, config, () -> true);
                else b.mutate(Kind.WITHDRAW, alice, null, 10, TEST, config, () -> true);
            }));
            assertEquals(5, results.stream().filter(Status.SUCCESS::equals).count());
            assertEquals(15, results.stream().filter(Status.INSUFFICIENT_FUNDS::equals).count());
            long transfers = a.history(alice, 1, config, () -> true).stream().filter(tx -> tx.kind() == Kind.TRANSFER).count();
            assertEquals(0, a.balance(alice, config, () -> true));
            assertEquals(transfers * 10, b.balance(bob, config, () -> true));

            var deposits = concurrently(20, index -> attempt(() ->
                    (index % 2 == 0 ? a : b).mutate(Kind.DEPOSIT, alice, null, 10, TEST, config, () -> true)));
            assertEquals(10, deposits.stream().filter(Status.SUCCESS::equals).count());
            assertEquals(10, deposits.stream().filter(Status.BALANCE_LIMIT::equals).count());
            assertEquals(100, a.balance(alice, config, () -> true));
        }
    }

    @Test
    void producesDeterministicLeaderboardAndHistoryPages() {
        var config = config(0, 500, 2, 2);
        try (var provider = provider(storageConfig())) {
            var repo = provider.economy();
            repo.mutate(Kind.SET, alice, null, 20, TEST, config, () -> true);
            repo.mutate(Kind.SET, bob, null, 20, TEST, config, () -> true);
            repo.mutate(Kind.SET, carol, null, 50, TEST, config, () -> true);
            assertEquals(List.of(carol, bob), repo.leaderboard(1, config, () -> true).stream()
                    .map(SqlEconomyRepository.Standing::player).toList());
            assertEquals(List.of(alice), repo.leaderboard(2, config, () -> true).stream()
                    .map(SqlEconomyRepository.Standing::player).toList());
            assertTrue(repo.leaderboard(Integer.MAX_VALUE, config, () -> true).isEmpty());
            repo.mutate(Kind.TRANSFER, carol, alice, 5, TEST, config, () -> true);
            repo.mutate(Kind.TRANSFER, alice, bob, 5, TEST, config, () -> true);
            assertEquals(List.of(Kind.TRANSFER, Kind.TRANSFER), repo.history(alice, 1, config, () -> true)
                    .stream().map(SqlEconomyRepository.Transaction::kind).toList());
            assertEquals(List.of(Kind.SET, Kind.INITIAL_BALANCE), repo.history(alice, 2, config, () -> true)
                    .stream().map(SqlEconomyRepository.Transaction::kind).toList());
            assertTrue(repo.history(alice, 3, config, () -> true).isEmpty());
        }
    }

    @Test
    void rejectsOverflowAndRecipientLimitWithoutCreatingLedgerRows() {
        var config = config(1, Long.MAX_VALUE, 0, 20);
        try (var provider = provider(storageConfig())) {
            var repo = provider.economy();
            repo.mutate(Kind.SET, bob, null, Long.MAX_VALUE, TEST, config, () -> true);
            assertEquals(Status.BALANCE_LIMIT, attempt(() -> repo.mutate(Kind.DEPOSIT, bob, null, 1, TEST, config, () -> true)));
            assertEquals(Status.BALANCE_LIMIT, attempt(() -> repo.mutate(Kind.TRANSFER, alice, bob, 1, TEST, config, () -> true)));
            assertEquals(1, repo.balance(alice, config, () -> true));
            assertEquals(1, repo.history(alice, 1, config, () -> true).size());
            assertEquals(2, repo.history(bob, 1, config, () -> true).size());
            assertEquals(Long.MAX_VALUE, repo.balance(bob, config, () -> true));
        }
    }

    @Test
    void rollsBackBothBalancesAndTheLedgerOnInsertFailure() throws Exception {
        var storage = storageConfig();
        var config = config(100, 500, 0, 20);
        try (var provider = provider(storage)) {
            var repo = provider.economy();
            repo.balance(alice, config, () -> true);
            repo.balance(bob, config, () -> true);
            rejectTransfers(storage);
            assertThrows(StorageException.class, () -> repo.mutate(Kind.TRANSFER, alice, bob, 10, TEST, config, () -> true));
            assertEquals(100, repo.balance(alice, config, () -> true));
            assertEquals(100, repo.balance(bob, config, () -> true));
            assertEquals(1, repo.history(alice, 1, config, () -> true).size());
            assertEquals(1, repo.history(bob, 1, config, () -> true).size());
        }
    }

    void rejectTransfers(StorageConfig storage) throws Exception {
    try (var connection = DriverManager.getConnection("jdbc:sqlite:" + storage.sqlite.path);
         var statement = connection.createStatement()) {
        statement.execute("""
                CREATE TRIGGER reject_test_transfer BEFORE INSERT ON economy_transactions
                WHEN NEW.transaction_type = 'TRANSFER' BEGIN
                    SELECT RAISE(ABORT, 'intentional transaction test failure');
                END
                """);
    }
    }

    static EconomyConfig config(long start, long maximum, int precision, int size) {
        return new EconomyConfig(true, new EconomyConfig.Currency("Coin", "Coins", "$", "{symbol}{amount}", precision),
                start, maximum, true, true, 1, true, size, size);
    }

    private static Status attempt(Runnable action) {
        try {
            action.run();
            return Status.SUCCESS;
        } catch (Rejected denied) {
            return denied.status;
        }
    }

    private static <T> List<T> concurrently(int count, IntFunction<T> action) throws Exception {
        var workers = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(workers.submit(() -> {
                    start.await();
                    return action.apply(index);
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        } finally {
            workers.shutdownNow();
        }
    }
}
