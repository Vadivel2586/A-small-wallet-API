package com.example.wallet;

import com.example.wallet.dto.AccountResponse;
import com.example.wallet.service.WalletService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WalletPersistenceTest {

    @TempDir
    Path tempDirectory;

    @Test
    void balancesAndIdempotencySurviveDatabaseRestart() {
        String databaseUrl = "jdbc:h2:file:" + tempDirectory.resolve("wallet-restart")
                .toAbsolutePath().toString().replace('\\', '/');
        JdbcDataSource firstDataSource = dataSource(databaseUrl);
        initializeSchema(firstDataSource);
        WalletService beforeRestart = service(firstDataSource);

        long sender = beforeRestart.createAccount().id();
        long recipient = beforeRestart.createAccount().id();
        beforeRestart.deposit(sender, 1_000L);
        AccountResponse originalTransfer = beforeRestart.transfer(sender, recipient, 300L, "restart-key");
        new JdbcTemplate(firstDataSource).execute("SHUTDOWN");

        JdbcDataSource restartedDataSource = dataSource(databaseUrl);
        initializeSchema(restartedDataSource);
        WalletService afterRestart = service(restartedDataSource);

        AccountResponse replay = afterRestart.transfer(sender, recipient, 300L, "restart-key");
        assertEquals(originalTransfer, replay);
        assertEquals(700L, afterRestart.getAccount(sender).balancePaise());
        assertEquals(300L, afterRestart.getAccount(recipient).balancePaise());
    }

    private static JdbcDataSource dataSource(String url) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(url);
        dataSource.setUser("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    private static void initializeSchema(JdbcDataSource dataSource) {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
    }

    private static WalletService service(JdbcDataSource dataSource) {
        return new WalletService(new JdbcTemplate(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }
}
