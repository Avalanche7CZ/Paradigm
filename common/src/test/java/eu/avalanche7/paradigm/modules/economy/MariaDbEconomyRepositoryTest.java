package eu.avalanche7.paradigm.modules.economy;

import java.sql.DriverManager;
import java.util.UUID;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import eu.avalanche7.paradigm.storage.StorageConfig;
import eu.avalanche7.paradigm.storage.identity.ServerIdentityService;
import eu.avalanche7.paradigm.storage.identity.StorageContext;
import eu.avalanche7.paradigm.storage.mysql.MysqlDialect;
import eu.avalanche7.paradigm.storage.mysql.MysqlStorageProvider;
import eu.avalanche7.paradigm.storage.sql.SqlStorageProvider;

@EnabledIfEnvironmentVariable(named = "PARADIGM_REGRESSION_MARIADB", matches = "true")
class MariaDbEconomyRepositoryTest extends SqlEconomyRepositoryTest {
    @Override StorageConfig storageConfig() {
        var config = new StorageConfig();
        config.provider = "mysql";
        config.sql.host = "127.0.0.1";
        config.sql.port = 33317;
        config.sql.database = "paradigm_regression";
        config.sql.username = "paradigm_test";
        config.sql.ssl = Boolean.parseBoolean(System.getenv("PARADIGM_ECONOMY_SQL_SSL"));
        config.sql.password = "disposable-regression";
        config.runtimeLibraries.enabled = false;
        config.networkId = "economy-test";
        config.serverId = UUID.randomUUID().toString();
        return config;
    }

    @Override void rejectTransfers(StorageConfig storage) throws Exception {
        try (var connection = DriverManager.getConnection(new MysqlDialect().jdbcUrl(storage),
                storage.sql.username, storage.sql.password);
             var statement = connection.createStatement()) {
            String trigger = "reject_transfer_" + storage.serverId.replace("-", "");
            statement.execute("""
                    CREATE TRIGGER %s BEFORE INSERT ON economy_transactions FOR EACH ROW
                    BEGIN
                        IF NEW.server_id = '%s' AND NEW.transaction_type = 'TRANSFER' THEN
                            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'intentional transaction test failure';
                        END IF;
                    END
                    """.formatted(trigger, storage.serverId));
        }
    }

    @Override SqlStorageProvider provider(StorageConfig config) {
        var identity = new ServerIdentityService(null, config);
        var provider = new MysqlStorageProvider(config, new StorageContext(identity.current()), identity, null, null);
        provider.initialize();
        return provider;
    }
}
