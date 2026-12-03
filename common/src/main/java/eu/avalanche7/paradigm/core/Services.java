package eu.avalanche7.paradigm.core;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;

import eu.avalanche7.paradigm.configs.*;
import eu.avalanche7.paradigm.data.AdminUtilityDataStore;
import eu.avalanche7.paradigm.data.ModerationDataStore;
import eu.avalanche7.paradigm.data.PlayerDataStore;
import eu.avalanche7.paradigm.modules.actions.ActionDispatcher;
import eu.avalanche7.paradigm.modules.actions.ActionRegistry;
import eu.avalanche7.paradigm.modules.actions.BuiltinActions;
import eu.avalanche7.paradigm.modules.actions.BuiltinConditions;
import eu.avalanche7.paradigm.modules.actions.ConditionRegistry;
import eu.avalanche7.paradigm.modules.actions.PlayerInputService;
import eu.avalanche7.paradigm.modules.audit.AuditService;
import eu.avalanche7.paradigm.modules.chat.ChatFormatter;
import eu.avalanche7.paradigm.modules.commands.AutomaticSpawnPlacement;
import eu.avalanche7.paradigm.modules.dashboard.customcommands.CustomCommandAdminService;
import eu.avalanche7.paradigm.modules.discord.DiscordService;
import eu.avalanche7.paradigm.modules.economy.ParadigmEconomy;
import eu.avalanche7.paradigm.modules.holograms.HologramService;
import eu.avalanche7.paradigm.modules.menus.MenuActions;
import eu.avalanche7.paradigm.modules.menus.MenuRegistry;
import eu.avalanche7.paradigm.modules.menus.MenuService;
import eu.avalanche7.paradigm.modules.moderation.PunishmentService;
import eu.avalanche7.paradigm.modules.permissions.PermissionAdminService;
import eu.avalanche7.paradigm.modules.permissions.PermissionsHandler;
import eu.avalanche7.paradigm.modules.tickets.TicketService;
import eu.avalanche7.paradigm.platform.Interfaces.IPlatformAdapter;
import eu.avalanche7.paradigm.storage.StorageService;
import eu.avalanche7.paradigm.utils.*;

public class Services {

    private Object server;
    private final Logger logger;
    private final ModuleLifecycle moduleLifecycle = new ModuleLifecycle(this);
    private final AtomicBoolean shutdownStarted = new AtomicBoolean();

    private final CMConfig cmConfigInstance;

    private final DebugLogger debugLoggerInstance;
    private final Lang langInstance;
    private final MessageParser messageParserInstance;
    private final PermissionsHandler permissionsHandlerInstance;
    private final Placeholders placeholdersInstance;
    private final TaskScheduler taskSchedulerInstance;
    private final PlayerDataStore playerDataStoreInstance;
    private final ModerationDataStore moderationDataStoreInstance;
    private final AdminUtilityDataStore adminUtilityDataStoreInstance;
    private final StorageService storageServiceInstance;
    private final GroupChatManager groupChatManagerInstance;
    private final CommandToggleStore commandToggleStoreInstance;
    private final IPlatformAdapter platformAdapter;

    private volatile AuditService auditService;
    private volatile TicketService ticketService;
    private volatile ActionDispatcher actionDispatcher;
    private volatile PlayerInputService playerInputService;
    private volatile MenuService menuService;
    private volatile PermissionAdminService permissionAdminService;
    private volatile CustomCommandAdminService customCommandAdminService;
    private volatile PunishmentService punishmentService;
    private volatile eu.avalanche7.paradigm.modules.moderation.WarnEscalationService warnEscalationService;
    private volatile eu.avalanche7.paradigm.modules.profile.PlayerProfileService playerProfileService;
    private volatile eu.avalanche7.paradigm.modules.afk.AfkService afkService;
    private volatile eu.avalanche7.paradigm.modules.playtime.PlaytimeService playtimeService;
    private volatile HologramService hologramService;
    private volatile CommandAccess commandAccess;
    private volatile PlayerMessenger playerMessenger;
    private volatile ChatFormatter chatFormatter;
    private volatile ParadigmEvents paradigmEvents;
    private final AutomaticSpawnPlacement automaticSpawnPlacement = new AutomaticSpawnPlacement(this);

    public AutomaticSpawnPlacement getAutomaticSpawnPlacement() {
        return automaticSpawnPlacement;
    }

    private volatile DiscordService discordService;
    private volatile eu.avalanche7.paradigm.modules.network.ManagedConfigSyncService managedConfigSyncService;
    private volatile eu.avalanche7.paradigm.modules.network.ServerHeartbeatPublisher serverHeartbeatPublisher;

    public Services(
            Logger logger,
            MainConfigHandler.Config mainConfig,
            AnnouncementsConfigHandler.Config announcementsConfig,
            MOTDConfigHandler.Config motdConfig,
            MentionConfigHandler.Config mentionConfig,
            RestartConfigHandler.Config restartConfig,
            ChatConfigHandler.Config chatConfig,
            CMConfig cmConfig,
            GroupChatManager groupChatManager,
            DebugLogger debugLogger,
            Lang lang,
            MessageParser messageParser,
            PermissionsHandler permissionsHandler,
            Placeholders placeholders,
            TaskScheduler taskScheduler,
            PlayerDataStore playerDataStore,
            ModerationDataStore moderationDataStore,
            AdminUtilityDataStore adminUtilityDataStore,
            StorageService storageService,
            CommandToggleStore commandToggleStore,
            IPlatformAdapter platformAdapter
    ) {
        this.logger = logger;
        this.cmConfigInstance = cmConfig;
        this.groupChatManagerInstance = groupChatManager;
        this.debugLoggerInstance = debugLogger;
        this.langInstance = lang;
        this.messageParserInstance = messageParser;
        this.permissionsHandlerInstance = permissionsHandler;
        this.placeholdersInstance = placeholders;
        this.taskSchedulerInstance = taskScheduler;
        this.playerDataStoreInstance = playerDataStore;
        this.moderationDataStoreInstance = moderationDataStore;
        this.adminUtilityDataStoreInstance = adminUtilityDataStore;
        this.storageServiceInstance = storageService;
        this.commandToggleStoreInstance = commandToggleStore;
        this.platformAdapter = platformAdapter;
        Placeholders.setNicknameResolver(player -> storageServiceInstance != null ? getNicknameService().nickname(player.getUUID()) : "");
    }

    private volatile eu.avalanche7.paradigm.modules.nick.NicknameService nicknameService;
    public synchronized eu.avalanche7.paradigm.modules.nick.NicknameService getNicknameService() {
        if (nicknameService == null) nicknameService = new eu.avalanche7.paradigm.modules.nick.NicknameService(
                () -> getStorageService().players(), () -> getPlatformAdapter() != null ? getPlatformAdapter().getOnlinePlayers() : java.util.List.of());
        return nicknameService;
    }

    private final ParadigmEconomy economy = new ParadigmEconomy(this);

    public ParadigmEconomy getEconomy() {
        return economy;
    }

    private final eu.avalanche7.paradigm.modules.vanish.VanishService vanishService =
            new eu.avalanche7.paradigm.modules.vanish.VanishService(this);

    public eu.avalanche7.paradigm.modules.vanish.VanishService getVanishService() {
        return vanishService;
    }

    private final eu.avalanche7.paradigm.configs.schema.ConfigApplyService configApplyService =
            new eu.avalanche7.paradigm.configs.schema.ConfigApplyService(this);

    public eu.avalanche7.paradigm.configs.schema.ConfigApplyService getConfigApplyService() {
        return configApplyService;
    }

    public boolean isStopping() {
        return moduleLifecycle.isStopping();
    }

    public boolean isModuleActive(ParadigmModule module) {
        return moduleLifecycle.isActive(module);
    }

    public boolean canDispatchModuleEvents(ParadigmModule module) {
        return moduleLifecycle.canDispatchEvents(module);
    }

    public BooleanSupplier moduleActivationGuard(ParadigmModule module) {
        return moduleLifecycle.activationGuard(module);
    }

    public void beginStopping() {
        if (!moduleLifecycle.beginStopping()) return;
        shutdownStep(logger, "cancelling command warmups", () -> CommandCooldowns.clearWarmups(this));
        if (permissionsHandlerInstance != null) shutdownStep(logger, "stopping permission sync", permissionsHandlerInstance::stopDefinitionSync);
        var configSync = managedConfigSyncService;
        if (configSync != null) shutdownStep(logger, "stopping managed config sync", configSync::stop);
        var heartbeat = serverHeartbeatPublisher;
        if (heartbeat != null) shutdownStep(logger, "stopping server heartbeat", heartbeat::stop);
        if (taskSchedulerInstance != null) shutdownStep(logger, "stopping the task scheduler", taskSchedulerInstance::onServerStopping);
    }

    public boolean reconcileModule(ParadigmModule module) {
        return moduleLifecycle.reconcile(module);
    }

    public void enableModule(ParadigmModule module) {
        moduleLifecycle.enable(module);
    }

    public void disableModule(ParadigmModule module) {
        moduleLifecycle.disable(module);
    }

    public void stopModule(ParadigmModule module, Object event) {
        moduleLifecycle.stop(module, event);
    }

    public void setServer(Object server) {
        if (server != null) {
            moduleLifecycle.setStopping(false);
        }
        this.server = server;
        if (this.server != null && this.taskSchedulerInstance != null) {
            this.taskSchedulerInstance.initialize(this.server);
        }
        if (this.permissionsHandlerInstance != null) {
            this.permissionsHandlerInstance.initialize();
        }
        if (this.platformAdapter != null) {
            this.platformAdapter.setMinecraftServer(server);
            this.platformAdapter.provideMessageParser(this.messageParserInstance);
        }
        PunishmentService punishments = this.punishmentService;
        if (this.server != null && punishments != null) {
            punishments.start();
        }
        refreshDiscoveredCommandPermissions();
    }

    public void shutdown() {
        beginStopping();
        if (!shutdownStarted.compareAndSet(false, true)) return;
        moduleLifecycle.stopRemaining();
        var input = playerInputService;
        if (input != null) shutdownStep(logger, "closing player input", input::shutdown);
        var punishments = punishmentService;
        if (punishments != null) shutdownStep(logger, "stopping the punishment cache refresher", punishments::stop);
        var playtime = playtimeService;
        if (playtime != null) shutdownStep(logger, "flushing pending playtime", playtime::stop);
        var afk = afkService;
        if (afk != null) shutdownStep(logger, "stopping the AFK watcher", afk::stop);
    }

    static void shutdownStep(Logger logger, String action, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException | LinkageError failure) {
            if (logger != null) logger.warn("[Paradigm] Shutdown: failed while {}; cleanup will continue.", action, failure);
        }
    }

    public int refreshDiscoveredCommandPermissions() {
        if (this.permissionsHandlerInstance == null) {
            return 0;
        }
        int changed = this.platformAdapter != null
                ? this.platformAdapter.discoverCommandPermissions(this.permissionsHandlerInstance, this.server)
                : this.permissionsHandlerInstance.discoverCommandTreeFromServer(this.server);
        if (this.platformAdapter != null) {
            try {
                this.platformAdapter.rewireCommandTreePermissions();
            } catch (Throwable failure) {
                if (logger != null) {
                    logger.warn("[Paradigm] Failed to rewire command tree permission checks.", failure);
                }
            }
        }
        return changed;
    }

    public Object getMinecraftServer() {
        if (this.server == null && logger != null) {
            logger.warn("Paradigm Services: MinecraftServer instance requested before it was set!");
        }
        return server;
    }

    public IPlatformAdapter getPlatformAdapter() {
        return platformAdapter;
    }

    public Logger getLogger() {
        return logger;
    }

    public DebugLogger getDebugLogger() {
        return debugLoggerInstance;
    }

    public Lang getLang() {
        return langInstance;
    }

    public MessageParser getMessageParser() {
        return messageParserInstance;
    }

    public PermissionsHandler getPermissionsHandler() {
        return permissionsHandlerInstance;
    }

    @Deprecated
    public Placeholders getPlaceholders() {
        return placeholdersInstance;
    }

    public TaskScheduler getTaskScheduler() {
        return taskSchedulerInstance;
    }

    public PlayerDataStore getPlayerDataStore() {
        return playerDataStoreInstance;
    }

    @Deprecated
    public ModerationDataStore getModerationDataStore() {
        return moderationDataStoreInstance;
    }

    @Deprecated
    public AdminUtilityDataStore getAdminUtilityDataStore() {
        return adminUtilityDataStoreInstance;
    }

    public StorageService getStorageService() {
        return storageServiceInstance;
    }

    public CommandToggleStore getCommandToggleStore() {
        return commandToggleStoreInstance;
    }

    public HologramService getHologramService() {
        HologramService current = hologramService;
        if (current == null) {
            synchronized (this) {
                current = hologramService;
                if (current == null) hologramService = current = new HologramService(this);
            }
        }
        return current;
    }

    public MainConfigHandler.Config getMainConfig() {
        return MainConfigHandler.getConfig();
    }

    public AnnouncementsConfigHandler.Config getAnnouncementsConfig() {
        return AnnouncementsConfigHandler.getConfig();
    }

    public MOTDConfigHandler.Config getMotdConfig() {
        return MOTDConfigHandler.getConfig();
    }

    @Deprecated
    public MentionConfigHandler.Config getMentionConfig() {
        return MentionConfigHandler.getConfig();
    }

    public RestartConfigHandler.Config getRestartConfig() {
        return RestartConfigHandler.getConfig();
    }

    public ChatConfigHandler.Config getChatConfig() {
        return ChatConfigHandler.getConfig();
    }

    public ChatFormatter getChatFormatter() {
        ChatFormatter current = chatFormatter;
        if (current != null) return current;
        synchronized (this) {
            if (chatFormatter == null) chatFormatter = new ChatFormatter(this);
            return chatFormatter;
        }
    }

    @Deprecated
    public TablistConfigHandler.Config getTablistConfig() {
        return TablistConfigHandler.getConfig();
    }

    public CMConfig getCmConfig() {
        return cmConfigInstance;
    }

    @Deprecated
    public GroupChatManager getGroupChatManager() {
        return groupChatManagerInstance;
    }

    @Deprecated
    public CooldownConfigHandler.Config getCooldownConfig() {
        return CooldownConfigHandler.getConfig();
    }

    public AuditService getAuditService() {
        AuditService current = auditService;
        if (current != null) return current;
        synchronized (this) {
            if (auditService == null) auditService = new AuditService(this, ForkJoinPool.commonPool());
            return auditService;
        }
    }

    public TicketService getTicketService() {
        TicketService current = ticketService;
        if (current != null) return current;
        synchronized (this) {
            if (ticketService == null) {
                ticketService = new TicketService(this);
            }
            return ticketService;
        }
    }

    public ActionDispatcher getActionDispatcher() {
        ActionDispatcher current = actionDispatcher;
        if (current != null) return current;
        synchronized (this) {
            if (actionDispatcher == null) {
                ActionRegistry actions =
                        new ActionRegistry();
                ConditionRegistry conditions =
                        new ConditionRegistry();
                BuiltinActions.register(actions, this);
                BuiltinConditions.register(conditions, this);
                MenuActions.register(actions, this, this::getMenuService);
                actionDispatcher = new ActionDispatcher(this, actions, conditions);
            }
            return actionDispatcher;
        }
    }

    public PlayerInputService getPlayerInputService() {
        PlayerInputService current = playerInputService;
        if (current != null) return current;
        synchronized (this) {
            if (playerInputService == null) {
                playerInputService = new PlayerInputService(this);
            }
            return playerInputService;
        }
    }

    public MenuService getMenuService() {
        MenuService current = menuService;
        if (current != null) return current;
        synchronized (this) {
            if (menuService == null) {
                menuService = new MenuService(
                        this,
                        new MenuRegistry(),
                        getActionDispatcher());
            }
            return menuService;
        }
    }

    public PermissionAdminService getPermissionAdminService() {
        PermissionAdminService current = permissionAdminService;
        if (current != null) return current;
        synchronized (this) {
            if (permissionAdminService == null) permissionAdminService = new PermissionAdminService(this, getAuditService());
            return permissionAdminService;
        }
    }

    public PunishmentService getPunishmentService() {
        PunishmentService current = punishmentService;
        if (current != null) return current;
        synchronized (this) {
            if (punishmentService == null) {
                punishmentService = new PunishmentService(this, getAuditService());
                if (this.server != null) punishmentService.start();
            }
            return punishmentService;
        }
    }

    public eu.avalanche7.paradigm.modules.moderation.WarnEscalationService getWarnEscalationService() {
        eu.avalanche7.paradigm.modules.moderation.WarnEscalationService current = warnEscalationService;
        if (current != null) return current;
        synchronized (this) {
            if (warnEscalationService == null) {
                warnEscalationService = new eu.avalanche7.paradigm.modules.moderation.WarnEscalationService(this);
            }
            return warnEscalationService;
        }
    }

    public eu.avalanche7.paradigm.modules.profile.PlayerProfileService getPlayerProfileService() {
        eu.avalanche7.paradigm.modules.profile.PlayerProfileService current = playerProfileService;
        if (current != null) return current;
        synchronized (this) {
            if (playerProfileService == null) {
                playerProfileService = new eu.avalanche7.paradigm.modules.profile.PlayerProfileService(this);
            }
            return playerProfileService;
        }
    }

    public eu.avalanche7.paradigm.modules.afk.AfkService getAfkService() {
        eu.avalanche7.paradigm.modules.afk.AfkService current = afkService;
        if (current != null) return current;
        synchronized (this) {
            if (afkService == null) afkService = new eu.avalanche7.paradigm.modules.afk.AfkService(this);
            return afkService;
        }
    }

    public eu.avalanche7.paradigm.modules.playtime.PlaytimeService getPlaytimeService() {
        eu.avalanche7.paradigm.modules.playtime.PlaytimeService current = playtimeService;
        if (current != null) return current;
        synchronized (this) {
            if (playtimeService == null) playtimeService = new eu.avalanche7.paradigm.modules.playtime.PlaytimeService(this);
            return playtimeService;
        }
    }

    public CommandAccess getCommandAccess() {
        CommandAccess current = commandAccess;
        if (current != null) return current;
        synchronized (this) {
            if (commandAccess == null) {
                commandAccess = new CommandAccess(permissionsHandlerInstance, commandToggleStoreInstance);
            }
            return commandAccess;
        }
    }

    public PlayerMessenger getPlayerMessenger() {
        PlayerMessenger current = playerMessenger;
        if (current != null) return current;
        synchronized (this) {
            if (playerMessenger == null) {
                playerMessenger = new PlayerMessenger(langInstance, messageParserInstance, platformAdapter,
                        logger, debugLoggerInstance);
            }
            return playerMessenger;
        }
    }

    public ParadigmEvents getParadigmEvents() {
        ParadigmEvents current = paradigmEvents;
        if (current != null) return current;
        synchronized (this) {
            if (paradigmEvents == null) paradigmEvents = new ParadigmEvents();
            return paradigmEvents;
        }
    }

    public DiscordService getDiscordService() {
        DiscordService current = discordService;
        if (current != null) return current;
        synchronized (this) {
            if (discordService == null) discordService = new DiscordService(this);
            return discordService;
        }
    }

    public CustomCommandAdminService getCustomCommandAdminService() {
        CustomCommandAdminService current = customCommandAdminService;
        if (current != null) return current;
        synchronized (this) {
            if (customCommandAdminService == null) customCommandAdminService = new CustomCommandAdminService(this);
            return customCommandAdminService;
        }
    }

    public eu.avalanche7.paradigm.modules.network.ManagedConfigSyncService getManagedConfigSyncService() {
        eu.avalanche7.paradigm.modules.network.ManagedConfigSyncService current = managedConfigSyncService;
        if (current != null) return current;
        synchronized (this) {
            if (managedConfigSyncService == null) managedConfigSyncService = new eu.avalanche7.paradigm.modules.network.ManagedConfigSyncService(this);
            return managedConfigSyncService;
        }
    }

    public eu.avalanche7.paradigm.modules.network.ServerHeartbeatPublisher getServerHeartbeatPublisher() {
        eu.avalanche7.paradigm.modules.network.ServerHeartbeatPublisher current = serverHeartbeatPublisher;
        if (current != null) return current;
        synchronized (this) {
            if (serverHeartbeatPublisher == null) serverHeartbeatPublisher = new eu.avalanche7.paradigm.modules.network.ServerHeartbeatPublisher(this);
            return serverHeartbeatPublisher;
        }
    }
}
