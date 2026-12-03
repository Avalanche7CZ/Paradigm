package eu.avalanche7.paradigm.storage.sql;

import org.slf4j.Logger;

import eu.avalanche7.paradigm.modules.audit.AuditRepository;
import eu.avalanche7.paradigm.modules.audit.SqlAuditRepository;
import eu.avalanche7.paradigm.modules.discord.DiscordAccountLinks;
import eu.avalanche7.paradigm.modules.discord.DiscordTicketRoomStore;
import eu.avalanche7.paradigm.modules.economy.SqlEconomyRepository;
import eu.avalanche7.paradigm.modules.tickets.SqlTicketRepository;
import eu.avalanche7.paradigm.modules.tickets.TicketRepository;
import eu.avalanche7.paradigm.storage.StorageCompatibilityException;
import eu.avalanche7.paradigm.storage.StorageConfig;
import eu.avalanche7.paradigm.storage.StorageProvider;
import eu.avalanche7.paradigm.storage.StorageProviderType;
import eu.avalanche7.paradigm.storage.StorageService;
import eu.avalanche7.paradigm.storage.identity.ServerIdentityService;
import eu.avalanche7.paradigm.storage.identity.StorageContext;
import eu.avalanche7.paradigm.storage.repository.AdminStateRepository;
import eu.avalanche7.paradigm.storage.repository.ManagedConfigRepository;
import eu.avalanche7.paradigm.storage.repository.ModerationRepository;
import eu.avalanche7.paradigm.storage.repository.PermissionRepository;
import eu.avalanche7.paradigm.storage.repository.PlayerRepository;
import eu.avalanche7.paradigm.storage.repository.ServerRepository;
import eu.avalanche7.paradigm.storage.repository.WarpRepository;
import eu.avalanche7.paradigm.storage.runtime.RuntimeJdbcDriverProvider;

public class SqlStorageProvider implements StorageProvider {
    private final StorageProviderType type;
    private final StorageConfig config;
    private final SqlConnectionProvider connections;
    private final SqlMigrationRunner migrations;
    private final StorageContext context;
    private final ServerIdentityService identityService;
    private final Logger logger;
    private final SqlExecutor executor;

    private PlayerRepository players;
    private String initializedPlaytimeIdentity;
    private WarpRepository warps;
    private final PermissionRepository permissions;
    private ModerationRepository moderation;
    private AdminStateRepository adminState;
    private ServerRepository servers;
    private ManagedConfigRepository managedConfig;
    private AuditRepository audit;
    private SqlTicketRepository tickets;
    private final SqlEconomyRepository economy;
    private boolean serverRegistered;

    public SqlStorageProvider(
            StorageProviderType type,
            StorageConfig config,
            SqlDialect dialect,
            StorageContext context,
            ServerIdentityService identityService,
            Logger logger,
            RuntimeJdbcDriverProvider runtimeDrivers
    ) {
        this.type = type;
        this.config = config;
        this.context = context;
        this.identityService = identityService;
        this.logger = logger;
        this.connections = new SqlConnectionProvider(config, dialect, runtimeDrivers);
        this.migrations = new SqlMigrationRunner(connections, logger);
        this.executor = new SqlExecutor(connections);
        this.permissions = new SqlPermissionRepository(executor, context);
        this.economy = new SqlEconomyRepository(executor, context);
    }

    @Override
    public void initialize() {
        migrations.runAvailableMigrations();
        initializedPlaytimeIdentity = playtimeStorageIdentity();
        this.players = new SqlPlayerRepository(executor, context, initializedPlaytimeIdentity);
        this.warps = new SqlWarpRepository(executor, context);
        this.moderation = new SqlModerationRepository(executor, context);
        this.adminState = new SqlAdminStateRepository(executor, context);
        this.servers = new SqlServerRepository(executor);
        this.managedConfig = new SqlManagedConfigRepository(executor);
        this.audit = new SqlAuditRepository(executor);
        this.tickets = new SqlTicketRepository(executor, context);
        if (identityService != null) {
            serverRegistered = identityService.registerWith(servers);
        }
        if (logger != null) {
            logger.info("Paradigm storage: SQL provider '{}' initialized for {}.", connections.dialect().name(), connections.safeTarget());
        }
    }

    @Override public StorageProviderType type() { return type; }
    @Override public String displayName() { return connections.dialect().name(); }
    @Override public PlayerRepository players() { return players; }
    @Override public WarpRepository warps() { return warps; }
    @Override public PermissionRepository permissions() { return permissions; }
    @Override public ModerationRepository moderation() { return moderation; }
    @Override public AdminStateRepository adminState() { return adminState; }
    @Override public ServerRepository servers() { return servers; }
    @Override public ManagedConfigRepository managedConfig() { return managedConfig; }
    @Override public AuditRepository audit() { return audit; }
    public SqlEconomyRepository economy() {
        return economy;
    }

    @Override public TicketRepository tickets() { return tickets; }
    @Override public eu.avalanche7.paradigm.storage.repository.DashboardLoginRepository dashboardLogins() { return new SqlDashboardLoginRepository(executor); }

    @Override
    public StorageService.StorageTestResult test() {
        boolean ok = connections.testConnection();
        return new StorageService.StorageTestResult(ok, displayName(), ok, ok ? "SQL connection succeeded." : "SQL connection failed.", migrationVersion(), "", "");
    }

    @Override public int migrationVersion() { return migrations.currentVersion(); }

    public DiscordTicketRoomStore discordTicketRooms() {
        return new DiscordTicketRoomStore(executor, context.networkId(), tickets);
    }

    public DiscordAccountLinks discordAccountLinks() {
        return new DiscordAccountLinks(executor, context.networkId());
    }

    public boolean serverRegistered() {
        return serverRegistered;
    }

    public String initializedPlaytimeIdentity() { return initializedPlaytimeIdentity; }

    public String playtimeStorageIdentity() {
        String actual = readPlaytimeStorageIdentity(executor);
        requirePlaytimeIdentity(initializedPlaytimeIdentity, actual);
        return actual;
    }

    static void requirePlaytimeIdentity(String expected, String actual) {
        if (expected != null && !expected.equals(actual)) throw new StorageCompatibilityException(
                "Playtime SQL target changed from " + expected + " to " + actual + "; stop writers and reconcile storage.");
    }

    static String readPlaytimeStorageIdentity(SqlExecutor executor) {
        return executor.query("SELECT metadata_value FROM storage_metadata WHERE metadata_key = 'database_id'", null, rs -> {
            if (!rs.next() || rs.getString(1) == null || !rs.getString(1).matches("(?i)([0-9a-f]{32}|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12})"))
                throw new StorageCompatibilityException("SQL database identity is missing or invalid; restore storage metadata from backup.");
            return "sql:" + rs.getString(1).toLowerCase(java.util.Locale.ROOT);
        });
    }

    @Override
    public void close() {
        connections.close();
    }
}
