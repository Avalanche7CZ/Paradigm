package eu.avalanche7.paradigm.modules.economy;

import static eu.avalanche7.paradigm.modules.permissions.ParadigmPermissions.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import eu.avalanche7.paradigm.api.EconomyService.Context;
import eu.avalanche7.paradigm.api.EconomyService.Status;
import eu.avalanche7.paradigm.core.ParadigmModule;
import eu.avalanche7.paradigm.core.Services;
import eu.avalanche7.paradigm.modules.economy.ParadigmEconomy.Session;
import eu.avalanche7.paradigm.modules.economy.ParadigmEconomy.Target;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Kind;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository.Rejected;
import eu.avalanche7.paradigm.modules.permissions.PermissionDefinition;
import eu.avalanche7.paradigm.modules.profile.PlayerProfileService;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandBuilder;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandContext;
import eu.avalanche7.paradigm.platform.Interfaces.ICommandSource;
import eu.avalanche7.paradigm.platform.Interfaces.IPlatformAdapter;
import eu.avalanche7.paradigm.platform.Interfaces.IPlayer;
import eu.avalanche7.paradigm.utils.PlayerConnection;

public final class EconomyModule implements ParadigmModule {
    private static final String BALANCE = "balance";
    private static final String PAY = "pay";
    private static final String BALTOP = "baltop";
    private static final String TRANSACTIONS = "transactions";
    private static final String ECO = "eco";

    private volatile EconomyConfig config;

    @Override public String getName() { return "Economy"; }

    @Override
    public void onLoad(Object event, Services services, Object modEventBus) {
        try {
            config = EconomyConfig.load(services.getPlatformAdapter().getConfig());
        } catch (IOException | RuntimeException invalid) {
            config = null;
            services.getLogger().error("Paradigm Economy: economy.json could not be loaded. Economy is disabled; correct the file and restart.", invalid);
        }
    }

    @Override public boolean isEnabled(Services services) { return config != null && config.enabled(); }

    @Override public void onEnable(Services services) { services.getEconomy().start(config); }

    @Override public void onDisable(Services services) { services.getEconomy().stop(); }

    @Override
    public void registerEventListeners(Object eventBus, Services services) {
        var events = moduleEvents(services);
        if (events == null) return;
        events.onPlayerJoin(event -> {
            IPlayer player = event.getPlayer();
            Target target = target(player);
            if (target != null) services.getEconomy().joined(target.id(), target.name());
        });
    }

    @Override
    public void registerCommands(Object dispatcher, Object access, Services services) {
        if (isEnabled(services)) new Commands(services).register();
    }

    // Several adapters report every non-player source as console, including command blocks.
    private static boolean privilegedConsole(ICommandSource source) {
        return source.isConsole() && source.hasPermissionLevel(4);
    }

    private static Target target(IPlayer player) {
        UUID id = player == null ? null : PlayerProfileService.parseCanonicalUuid(player.getUUID());
        return id == null ? null : new Target(id, player.getName());
    }

    private record Line(String key, String fallback, String... values) {
        private static final Pattern PLACEHOLDER = Pattern.compile("\\{[a-z]+}");

        String render(String template) {
            Map<String, String> replacements = new HashMap<>();
            for (int i = 0; i < values.length; i += 2) replacements.put(values[i], values[i + 1]);
            return PLACEHOLDER.matcher(template).replaceAll(match ->
                    Matcher.quoteReplacement(replacements.getOrDefault(match.group(), match.group())));
        }
    }

    private record Caller(ICommandSource source, Target player, PlayerConnection connection) {
        Caller(ICommandSource source) {
            this(source, target(source.getPlayer()), source.getPlayer() == null ? null : new PlayerConnection(source.getPlayer()));
        }

        boolean current(IPlatformAdapter platform) {
            return player == null ? privilegedConsole(source) : connection.matches(platform.getPlayerByUuid(player.id().toString()));
        }

        Context context() {
            return new Context("command", player == null ? "console" : player.id().toString(), null);
        }
    }

    private static final class Commands {
        private final Services services;
        private final ParadigmEconomy economy;
        private final IPlatformAdapter platform;

        Commands(Services services) {
            this.services = services;
            this.economy = services.getEconomy();
            this.platform = services.getPlatformAdapter();
        }

        void register() {
            for (String root : List.of(BALANCE, "bal", "money")) {
                platform.registerCommand(literal(root)
                        .requires(src -> allowed(src, BALANCE, ECONOMY_BALANCE))
                        .executes(ctx -> balance(ctx, null))
                        .then(player(BALANCE, ECONOMY_BALANCE_OTHERS)
                                .executes(ctx -> balance(ctx, ctx.getStringArgument("player")))));
            }
            platform.registerCommand(literal(PAY)
                    .requires(src -> src.isPlayer() && allowed(src, PAY, ECONOMY_PAY))
                    .then(player(PAY, ECONOMY_PAY).then(amount().executes(ctx -> mutate(ctx, PAY, ECONOMY_PAY, Kind.TRANSFER)))));
            platform.registerCommand(paged(literal(BALTOP).requires(src -> allowed(src, BALTOP, ECONOMY_BALTOP)), this::leaderboard));
            platform.registerCommand(paged(literal(TRANSACTIONS)
                    .requires(src -> src.isPlayer() && allowed(src, TRANSACTIONS, ECONOMY_TRANSACTIONS)),
                    (ctx, page) -> history(ctx, null, page)));
            platform.registerCommand(literal(ECO).requires(src -> allowed(src, ECO, ECONOMY_GIVE)
                            || allowed(src, ECO, ECONOMY_TAKE) || allowed(src, ECO, ECONOMY_SET)
                            || allowed(src, ECO, ECONOMY_RESET) || allowed(src, ECO, ECONOMY_HISTORY))
                    .then(admin("give", ECONOMY_GIVE, Kind.DEPOSIT))
                    .then(admin("take", ECONOMY_TAKE, Kind.WITHDRAW))
                    .then(admin("set", ECONOMY_SET, Kind.SET))
                    .then(admin("reset", ECONOMY_RESET, Kind.RESET))
                    .then(literal("history").requires(src -> allowed(src, ECO, ECONOMY_HISTORY))
                            .then(paged(player(ECO, ECONOMY_HISTORY),
                                    (ctx, page) -> history(ctx, ctx.getStringArgument("player"), page)))));
        }

        private ICommandBuilder literal(String word) { return platform.createCommandBuilder().literal(word); }

        private ICommandBuilder amount() {
            return platform.createCommandBuilder().argument("amount", ICommandBuilder.ArgumentType.WORD);
        }

        private ICommandBuilder player(String command, PermissionDefinition permission) {
            return platform.createCommandBuilder().argument("player", ICommandBuilder.ArgumentType.WORD)
                    .requires(src -> allowed(src, command, permission))
                    .suggests((ctx, input) -> platform.getVisiblePlayerNames(ctx.getSource().getPlayer()));
        }

        private ICommandBuilder admin(String label, PermissionDefinition permission, Kind kind) {
            var target = player(ECO, permission);
            if (kind == Kind.RESET) target.executes(ctx -> mutate(ctx, ECO, permission, kind));
            else target.then(amount().executes(ctx -> mutate(ctx, ECO, permission, kind)));
            return literal(label).requires(src -> allowed(src, ECO, permission)).then(target);
        }

        private ICommandBuilder paged(ICommandBuilder builder, BiFunction<ICommandContext, Integer, Integer> run) {
            return builder.executes(ctx -> run.apply(ctx, 1))
                    .then(platform.createCommandBuilder().argument("page", ICommandBuilder.ArgumentType.INTEGER)
                            .executes(ctx -> run.apply(ctx, ctx.getIntArgument("page"))));
        }

        private int balance(ICommandContext ctx, String query) {
            return run(ctx, BALANCE, query == null ? ECONOMY_BALANCE : ECONOMY_BALANCE_OTHERS, query, false,
                    (session, selected, caller) -> List.of(new Line("balance", "{player}: {balance}",
                            "{player}", selected.name(), "{balance}", format(session, economy.balance(session, selected.id())))));
        }

        private int mutate(ICommandContext ctx, String command, PermissionDefinition permission, Kind kind) {
            BigDecimal amount = null;
            if (kind != Kind.RESET) {
                try {
                    amount = EconomyConfig.parseCommandAmount(ctx.getStringArgument("amount"));
                } catch (IllegalArgumentException invalid) {
                    return error(ctx.getSource(), Status.INVALID_AMOUNT);
                }
            }
            BigDecimal value = amount;
            return run(ctx, command, permission, ctx.getStringArgument("player"), kind == Kind.TRANSFER,
                    (session, selected, caller) -> {
                        long units = ParadigmEconomy.mutationUnits(session.config(), kind, value);
                        boolean transfer = kind == Kind.TRANSFER;
                        if (transfer && caller.player() == null) throw new Rejected(Status.NOT_AUTHORIZED);
                        UUID account = transfer ? caller.player().id() : selected.id();
                        var change = economy.change(session, kind, account, transfer ? selected.id() : null, units, caller.context());
                        if (transfer) {
                            return List.of(new Line("paid", "Paid {amount} to {player}. Your balance is {balance}.",
                                    "{amount}", format(session, units), "{player}", selected.name(),
                                    "{balance}", format(session, change.balance())));
                        }
                        return List.of(new Line("updated", "Updated {player}'s balance to {balance}. Transaction #{id}.",
                                "{player}", selected.name(), "{balance}", format(session, change.balance()),
                                "{id}", change.transactionId().toString()));
                    });
        }

        private int leaderboard(ICommandContext ctx, int page) {
            if (page < 1) return invalidPage(ctx.getSource());
            return run(ctx, BALTOP, ECONOMY_BALTOP, null, false, (session, selected, caller) -> {
                var rows = economy.leaderboard(session, page);
                List<Line> lines = page("leaderboard", "Balance leaderboard, page {page}", page, rows.isEmpty());
                long rank = ((long) page - 1) * session.config().leaderboardPageSize();
                for (var row : rows) lines.add(new Line("rank", "#{rank} {player}: {balance}",
                        "{rank}", Long.toString(++rank), "{player}", economy.storedName(row.player()),
                        "{balance}", format(session, row.balance())));
                return lines;
            });
        }

        private int history(ICommandContext ctx, String query, int page) {
            if (page < 1) return invalidPage(ctx.getSource());
            return run(ctx, query == null ? TRANSACTIONS : ECO,
                    query == null ? ECONOMY_TRANSACTIONS : ECONOMY_HISTORY, query, false,
                    (session, selected, caller) -> {
                        var rows = economy.history(session, selected.id(), page);
                        var lines = page("history", "Transaction history for {player}, page {page}", page, rows.isEmpty(),
                                "{player}", selected.name());
                        Map<UUID, String> names = new HashMap<>();
                        for (var tx : rows) {
                            String sender = tx.sender() == null ? "—" : names.computeIfAbsent(tx.sender(), economy::storedName);
                            String recipient = tx.recipient() == null ? "—" : names.computeIfAbsent(tx.recipient(), economy::storedName);
                            lines.add(new Line("entry", "#{id} {time} {type}: {amount} | {sender} → {recipient} | balance {balance} | {source} | {actor} | {reason}",
                                    "{id}", Long.toString(tx.id()), "{time}", Instant.ofEpochMilli(tx.time()).toString(),
                                    "{type}", tr("type." + tx.kind().name().toLowerCase(Locale.ROOT), tx.kind().name()),
                                    "{amount}", format(session, tx.amount()), "{sender}", sender, "{recipient}", recipient,
                                    "{balance}", format(session, tx.balanceFor(selected.id())), "{source}", tx.context().source(),
                                    "{actor}", tx.context().actor(), "{reason}", tx.context().reason() == null ? "—" : tx.context().reason()));
                        }
                        return lines;
                    });
        }

        private List<Line> page(String key, String title, int page, boolean empty, String... values) {
            List<Line> lines = new ArrayList<>();
            String[] replacements = java.util.Arrays.copyOf(values, values.length + 2);
            replacements[values.length] = "{page}";
            replacements[values.length + 1] = Integer.toString(page);
            lines.add(new Line(key, title, replacements));
            if (empty) lines.add(new Line("empty", "No entries on this page."));
            return lines;
        }

        private int run(ICommandContext ctx, String root, PermissionDefinition permission,
                        String query, boolean payment, Work work) {
            var source = ctx.getSource();
            if (!allowed(source, root, permission)) return error(source, Status.NOT_AUTHORIZED);
            var caller = new Caller(source);
            if (query == null && caller.player() == null && !BALTOP.equals(root)) {
                send(source, new Line("player_only", "This command requires a player or an explicit player target."), false);
                return 0;
            }
            Target immediate = query == null ? caller.player() : online(query);
            Session session = economy.session();
            economy.submit(session, state -> {
                Target selected = immediate != null || query == null ? immediate : economy.resolveStored(query);
                economy.authorize(state, () -> {
                    if (!caller.current(platform) || !allowed(source, root, permission)) {
                        throw new Rejected(Status.NOT_AUTHORIZED);
                    }
                    if (query != null && PlayerProfileService.parseCanonicalUuid(query) == null
                            && !services.getPlayerProfileService().matchesOnlineIdentity(query, selected.id())) {
                        throw new Rejected(Status.ACCOUNT_NOT_FOUND);
                    }
                    if (payment && !state.config().allowOfflinePayments()
                            && platform.getPlayerByUuid(selected.id().toString()) == null) {
                        throw new Rejected(Status.OFFLINE_RECIPIENT);
                    }
                });
                return work.run(state, selected, caller);
            }).thenAccept(result -> platform.executeOnServerThread(() -> {
                if (services.isStopping() || !caller.current(platform) || !allowed(source, root, permission)) return;
                if (result.status() != Status.SUCCESS) error(source, result.status());
                else result.value().forEach(line -> send(source, line, true));
            }));
            return 1;
        }

        private Target online(String query) {
            UUID id = PlayerProfileService.parseCanonicalUuid(query);
            return target(id == null ? platform.getPlayerByName(query) : platform.getPlayerByUuid(id.toString()));
        }

        private boolean allowed(ICommandSource source, String command, PermissionDefinition permission) {
            if (source == null || !services.getCommandToggleStore().isEnabled(command)) return false;
            IPlayer player = source.getPlayer();
            if (player == null) return privilegedConsole(source);
            return services.getPermissionsHandler().hasPermission(player, permission)
                    && (permission != ECONOMY_BALANCE_OTHERS
                        || services.getPermissionsHandler().hasPermission(player, ECONOMY_BALANCE));
        }

        private int invalidPage(ICommandSource source) {
            send(source, new Line("invalid_page", "Page must be a positive whole number."), false);
            return 0;
        }

        private int error(ICommandSource source, Status status) {
            String fallback = switch (status) {
                case INVALID_AMOUNT -> "Enter a valid amount using the configured currency precision and payment minimum.";
                case INSUFFICIENT_FUNDS -> "The account has insufficient funds.";
                case BALANCE_LIMIT -> "The resulting balance would exceed the currency limit.";
                case ACCOUNT_NOT_FOUND -> "No unique known player matches that name or UUID.";
                case SELF_TRANSFER -> "You cannot pay yourself.";
                case PAYMENTS_DISABLED -> "Player payments are disabled.";
                case OFFLINE_RECIPIENT -> "The recipient must be online.";
                case NOT_AUTHORIZED -> "You are not authorized to run this economy operation.";
                case FEATURE_DISABLED -> "This economy feature is disabled.";
                case MODULE_DISABLED -> "Economy is disabled.";
                case PRECISION_MISMATCH -> "Economy currency precision does not match stored data. Contact an administrator.";
                case OUTCOME_UNKNOWN -> "The transaction outcome could not be confirmed. Check the history before trying again.";
                default -> "Economy storage is unavailable or the operation failed.";
            };
            send(source, new Line("error." + status.name().toLowerCase(Locale.ROOT), fallback), false);
            return 0;
        }

        private String tr(String key, String fallback) {
            return services.getPlayerMessenger().translate("economy." + key, fallback);
        }

        private void send(ICommandSource source, Line line, boolean success) {
            String message = line.render(tr(line.key(), line.fallback()));
            var component = platform.createLiteralComponent(message);
            if (success) platform.sendSuccess(source, component, false);
            else platform.sendFailure(source, component);
        }

        private static String format(Session session, long amount) { return session.config().currency().display(amount); }

        @FunctionalInterface
        private interface Work {
            List<Line> run(Session session, Target selected, Caller caller);
        }
    }
}
