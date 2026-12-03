package eu.avalanche7.paradigm.modules.economy;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import eu.avalanche7.paradigm.api.EconomyService.Context;
import eu.avalanche7.paradigm.api.EconomyService.Status;
import eu.avalanche7.paradigm.core.Services;
import eu.avalanche7.paradigm.modules.permissions.ParadigmPermissions;
import eu.avalanche7.paradigm.modules.permissions.PermissionDefinition;
import eu.avalanche7.paradigm.modules.permissions.PermissionsHandler;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandBuilder;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandContext;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandSource;
import eu.avalanche7.paradigm.platform.Interfaces.IComponent;
import eu.avalanche7.paradigm.platform.Interfaces.IConfig;
import eu.avalanche7.paradigm.platform.Interfaces.IEventSystem;
import eu.avalanche7.paradigm.platform.Interfaces.IPlatformAdapter;
import eu.avalanche7.paradigm.platform.Interfaces.IPlayer;
import eu.avalanche7.paradigm.storage.StorageConfig;
import eu.avalanche7.paradigm.storage.StorageService;
import eu.avalanche7.paradigm.storage.model.StoredPlayerProfile;
import eu.avalanche7.paradigm.support.TestPlatformAdapter;
import eu.avalanche7.paradigm.support.TestPlayer;
import eu.avalanche7.paradigm.utils.CommandToggleStore;
import eu.avalanche7.paradigm.utils.DebugLogger;
import eu.avalanche7.paradigm.utils.Placeholders;

class EconomyModuleTest {
    @TempDir Path temp;
    private static final Context TEST = new Context("test", "integration", null);

    @Test
    void defaultsToDisabledAndValidatesConfiguration() throws Exception {
        IConfig platformConfig = config(temp);
        assertFalse(EconomyConfig.load(platformConfig).enabled());
        var path = platformConfig.resolveConfigPath("paradigm/economy.json");
        for (String invalid : List.of(
                "{\"startingBalance\": -1}",
                "{\"startingBalance\": 3, \"maximumBalance\": 2}",
                "{\"payments\":{\"minimumAmount\":0}}",
                "{\"payments\":{\"minimumAmount\":0.001}}",
                "{\"leaderboard\":{\"pageSize\":0}}",
                "{\"maximumBalance\":1e1000}")) {
            Files.writeString(path, invalid);
            assertThrows(RuntimeException.class, () -> EconomyConfig.load(platformConfig));
            assertEquals(invalid, Files.readString(path));
        }
        Files.writeString(path, """
                {"enabled": true, "currency": {"decimalPlaces": 0, "nameSingular": "Coin",
                 "namePlural": "Coins", "symbol": "¤", "format": "{amount} {name}"}}
                """);
        var config = EconomyConfig.load(platformConfig);
        assertEquals(1, config.minimumPayment());
        assertEquals("1 Coin", config.currency().display(1));
        assertEquals("2 Coins", config.currency().display(2));
        assertThrows(IllegalArgumentException.class, () -> config.units(new BigDecimal("1.0")));
    }

    @Test
    void apiSharesValidationAndServesKnownAccountsAcrossActivation() throws Exception {
        try (var fixture = new Fixture(temp, true)) {
            var api = fixture.services.getEconomy();
            fixture.join();
            fixture.join();
            assertEquals(Status.SUCCESS, api.getBalance(fixture.alice).toCompletableFuture().get().status());
            assertEquals(Status.ACCOUNT_NOT_FOUND, api.getBalance(UUID.randomUUID()).toCompletableFuture().get().status());
            assertEquals(Status.SELF_TRANSFER, api.transfer(fixture.alice, fixture.alice, new BigDecimal("1"), TEST)
                    .toCompletableFuture().get().status());
            for (String amount : List.of("-1", "0", "0.001", "9223372036854775808", "1e10000")) {
                assertEquals(Status.INVALID_AMOUNT, api.transfer(fixture.alice, fixture.bob, new BigDecimal(amount), TEST)
                        .toCompletableFuture().get().status());
            }
            for (String amount : List.of("NaN", "Infinity", "1e3", "0.1.0")) {
                assertThrows(IllegalArgumentException.class, () -> EconomyConfig.parseCommandAmount(amount));
            }
            assertEquals(Status.SUCCESS, api.deposit(fixture.alice, new BigDecimal("5.20"), TEST).toCompletableFuture().get().status());
            assertTrue(api.has(fixture.alice, new BigDecimal("12.20")).toCompletableFuture().get().sufficient());
            assertEquals(Status.INSUFFICIENT_FUNDS, api.withdraw(fixture.alice, new BigDecimal("12.21"), TEST)
                    .toCompletableFuture().get().status());
            assertEquals(2, fixture.storage.economy().history(fixture.alice, 1, api.session().config(), () -> true).size());
            fixture.services.disableModule(fixture.module);
            fixture.join();
            assertFalse(api.available());
            assertEquals(Status.MODULE_DISABLED, api.setBalance(fixture.alice, BigDecimal.ZERO, TEST)
                    .toCompletableFuture().get().status());
            fixture.services.enableModule(fixture.module);
            assertEquals(new BigDecimal("12.20"), api.getBalance(fixture.alice).toCompletableFuture().get().balance());
        }
    }

    @Test
    void queuedMutationCannotCrossAnActivationBoundary() throws Exception {
        try (var fixture = new Fixture(temp, true)) {
            fixture.join();
            fixture.drain();
            var api = fixture.services.getEconomy();
            var release = new CountDownLatch(1);
            fixture.storage.runStorageAsync("economy-test-queue", () -> {
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            var pending = api.deposit(fixture.alice, BigDecimal.ONE, TEST).toCompletableFuture();
            try {
                fixture.services.disableModule(fixture.module);
                fixture.services.enableModule(fixture.module);
            } finally {
                release.countDown();
            }
            assertEquals(Status.MODULE_DISABLED, pending.get(5, TimeUnit.SECONDS).status());
            assertEquals(new BigDecimal("7.00"), api.getBalance(fixture.alice).toCompletableFuture().get().balance());
        }
    }

    @Test
    void disabledModuleDoesNotRegisterCommandsOrInitializeAccounts() throws Exception {
        try (var fixture = new Fixture(temp, false)) {
            assertTrue(fixture.commands.isEmpty());
            assertFalse(fixture.services.getEconomy().available());
            fixture.join();
            fixture.drain();
            assertTrue(fixture.storage.players().getProfile(fixture.alice.toString()).isEmpty());
        }
    }

    @Test
    void offlineLookupUsesUuidSupportsRenameAndRejectsAmbiguousNames() throws Exception {
        try (var fixture = new Fixture(temp, true)) {
            fixture.join();
            assertTrue(fixture.execute("pay/player/amount", Map.of("player", "offlinE", "amount", "2.50"), fixture.player()));
            fixture.runServerTask();
            fixture.runServerTask();
            assertTrue(fixture.output.get(0).contains("Paid $2.50 to Offline"));
            var economy = fixture.services.getEconomy();
            assertEquals(new BigDecimal("9.50"), economy.getBalance(fixture.bob).toCompletableFuture().get().balance());
            fixture.save(fixture.bob, "Renamed");
            assertTrue(fixture.execute("eco/history/player", Map.of("player", "Renamed"), fixture.console()));
            fixture.runServerTask();
            fixture.runServerTask();
            assertTrue(fixture.output.stream().anyMatch(line -> line.contains("history for Renamed")));
            assertTrue(fixture.output.stream().anyMatch(line -> line.contains("Alice → Renamed")));
            fixture.save(UUID.randomUUID(), "Renamed");
            assertTrue(fixture.execute("pay/player/amount", Map.of("player", "Renamed", "amount", "1"), fixture.player()));
            fixture.runServerTask();
            assertTrue(fixture.output.get(fixture.output.size() - 1).contains("No unique known player"));
            assertEquals(new BigDecimal("9.50"), economy.getBalance(fixture.bob).toCompletableFuture().get().balance());
        }
    }

    @Test
    void authorizationIsRecheckedAfterQueuedCommandAndPrivateRoutesAreRestricted() throws Exception {
        try (var fixture = new Fixture(temp, true)) {
            fixture.join();
            assertFalse(fixture.execute("balance/player", Map.of("player", "Offline"), fixture.player()));
            assertFalse(fixture.execute("eco/history/player", Map.of("player", "Offline"), fixture.player()));
            assertFalse(fixture.execute("eco/give/player/amount", Map.of("player", "Offline", "amount", "1"), fixture.player()));
            assertFalse(fixture.execute("transactions", Map.of(), fixture.console()));

            var release = new CountDownLatch(1);
            fixture.storage.runStorageAsync("economy-test-queue", () -> {
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(fixture.execute("pay/player/amount", Map.of("player", "Offline", "amount", "1"), fixture.player()));
                fixture.payAllowed = false;
            } finally {
                release.countDown();
            }
            fixture.runServerTask();
            fixture.runServerTask();
            assertTrue(fixture.output.isEmpty());
            var api = fixture.services.getEconomy();
            assertEquals(new BigDecimal("7.00"), api.getBalance(fixture.alice).toCompletableFuture().get().balance());
            assertEquals(new BigDecimal("7.00"), api.getBalance(fixture.bob).toCompletableFuture().get().balance());
        }
    }

    private static IConfig config(Path path) {
        return new IConfig() {
            @Override public Path getConfigDirectory() { return path; }
            @Override public String getModId() { return "paradigm"; }
        };
    }

    private static final class Fixture implements AutoCloseable {
        final UUID alice = UUID.randomUUID();
        final UUID bob = UUID.randomUUID();
        final TestPlayer player = new TestPlayer("Alice", alice.toString(), "minecraft:overworld");
        final Thread server = Thread.currentThread();
        final EconomyModule module = new EconomyModule();
        final LinkedBlockingQueue<Runnable> serverTasks = new LinkedBlockingQueue<>();
        final Map<String, Builder> commands = new HashMap<>();
        final List<String> output = new ArrayList<>();
        final StorageService storage;
        final Services services;
        private IEventSystem.PlayerJoinEventListener joinListener;
        boolean payAllowed = true;

        Fixture(Path directory, boolean enabled) throws Exception {
            var logger = LoggerFactory.getLogger(getClass());
            var debug = new DebugLogger(null);
            var config = config(directory);
            var economyPath = config.resolveConfigPath("paradigm/economy.json");
            Files.createDirectories(economyPath.getParent());
            Files.writeString(economyPath, "{\"enabled\":" + enabled + ", \"startingBalance\": 7}");
            var options = new StorageConfig();
            options.sqlite.path = directory.resolve("test-economy.db").toString();
            options.runtimeLibraries.enabled = false;
            options.persist(config, logger);
            storage = new StorageService(logger, debug, config, null, null, null, null);
            var delegate = TestPlatformAdapter.create(new Placeholders(), Map.of());
            var events = (IEventSystem) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{IEventSystem.class},
                    (proxy, method, args) -> {
                        if ("onPlayerJoin".equals(method.getName())) joinListener = (IEventSystem.PlayerJoinEventListener) args[0];
                        return null;
                    });
            var platform = (IPlatformAdapter) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{IPlatformAdapter.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getConfig" -> config;
                        case "getEventSystem" -> events;
                        case "getPlayerByName" -> {
                            assertSame(server, Thread.currentThread());
                            yield player.getName().equalsIgnoreCase((String) args[0]) ? player : null;
                        }
                        case "getPlayerByUuid" -> {
                            assertSame(server, Thread.currentThread());
                            yield alice.toString().equals(args[0]) ? player : null;
                        }
                        case "executeOnServerThread" -> {
                            serverTasks.add((Runnable) args[0]);
                            yield null;
                        }
                        case "createCommandBuilder" -> new Builder();
                        case "registerCommand" -> {
                            Builder builder = (Builder) args[0];
                            commands.put(builder.name, builder);
                            yield null;
                        }
                        case "sendSuccess", "sendFailure" -> {
                            assertSame(server, Thread.currentThread());
                            output.add(((IComponent) args[1]).getRawText());
                            yield null;
                        }
                        default -> method.invoke(delegate, args);
                    });
            var permissions = new PermissionsHandler(logger, null, debug, platform, null, storage) {
                @Override public boolean hasPermission(IPlayer player, PermissionDefinition definition) {
                    assertSame(server, Thread.currentThread());
                    if (definition == ParadigmPermissions.ECONOMY_PAY) return payAllowed;
                    return definition.fallbackLevel() == 0;
                }
            };
            var toggles = new CommandToggleStore(logger, debug, config);
            services = new Services(logger, null, null, null, null, null, null, null, null, debug,
                    null, null, permissions, null, null, null, null, null, storage, toggles, platform);
            module.onLoad(null, services, null);
            module.registerEventListeners(null, services);
            services.enableModule(module);
            module.registerCommands(null, null, services);
            save(bob, "Offline");
        }

        void join() {
            joinListener.onPlayerJoin(new IEventSystem.PlayerJoinEvent() {
                @Override public IPlayer getPlayer() { return player; }
                @Override public IComponent getJoinMessage() { return null; }
                @Override public void setJoinMessage(IComponent message) {}
            });
        }

        void save(UUID id, String name) {
            storage.players().upsertProfile(new StoredPlayerProfile(id.toString(), name, 1L, 2L));
        }

        void drain() throws Exception {
            storage.submitAcknowledged(() -> null).get(5, TimeUnit.SECONDS);
        }

        void runServerTask() throws Exception {
            var task = serverTasks.poll(3, TimeUnit.SECONDS);
            assertNotNull(task);
            task.run();
        }

        ICommandSource player() { return source(player); }
        ICommandSource console() { return source(null); }

        private ICommandSource source(IPlayer caller) {
            return new ICommandSource() {
                @Override public IPlayer getPlayer() { return caller; }
                @Override public String getSourceName() { return caller == null ? "console" : caller.getName(); }
                @Override public boolean hasPermissionLevel(int level) { return caller == null || level == 0; }
                @Override public boolean isConsole() { return caller == null; }
                @Override public Object getOriginalSource() { return this; }
            };
        }

        boolean execute(String route, Map<String, String> args, ICommandSource source) throws Exception {
            var segments = route.split("/");
            Builder node = commands.get(segments[0]);
            if (!node.requirement.test(source)) return false;
            for (int index = 1; index < segments.length; index++) {
                node = node.children.get(segments[index]);
                if (!node.requirement.test(source)) return false;
            }
            return node.action.execute(new ICommandContext() {
                @Override public ICommandSource getSource() { return source; }
                @Override public String getStringArgument(String name) { return args.get(name); }
                @Override public int getIntArgument(String name) { return Integer.parseInt(args.get(name)); }
                @Override public boolean getBooleanArgument(String name) { return Boolean.parseBoolean(args.get(name)); }
                @Override public IPlayer getPlayerArgument(String name) { return null; }
                @Override public Object getOriginalContext() { return this; }
            }) != 0;
        }

        @Override public void close() {
            services.disableModule(module);
            storage.close();
        }
    }

    private static final class Builder implements ICommandBuilder {
        String name;
        Predicate<ICommandSource> requirement = ignored -> true;
        CommandExecutor action;
        final Map<String, Builder> children = new HashMap<>();
        @Override public ICommandBuilder literal(String value) { name = value; return this; }
        @Override public ICommandBuilder argument(String value, ArgumentType type) { name = value; return this; }
        @Override public ICommandBuilder requires(Predicate<ICommandSource> value) { requirement = value; return this; }
        @Override public ICommandBuilder executes(CommandExecutor value) { action = value; return this; }
        @Override public ICommandBuilder then(ICommandBuilder child) {
            Builder builder = (Builder) child;
            children.put(builder.name, builder);
            return this;
        }
        @Override public Object build() { return this; }
    }
}
