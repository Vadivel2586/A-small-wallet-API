package com.example.wallet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.wallet.dto.AccountResponse;
import com.example.wallet.controller.WalletController;
import com.example.wallet.exception.ApiExceptionHandler;
import com.example.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WalletTransferIntegrationTest {

    private MockMvc mockMvc;

    private ObjectMapper objectMapper;

    private WalletService walletService;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:wallet-test-" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);

        walletService = new WalletService(new JdbcTemplate(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        objectMapper = new ObjectMapper();
        mockMvc = MockMvcBuilders.standaloneSetup(new WalletController(walletService))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @Test
    void createsAccountDepositsAndReadsBalance() throws Exception {
        MvcResult created = mockMvc.perform(post("/accounts"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andReturn();
        long accountId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("id").asLong();

        mockMvc.perform(post("/accounts/{id}/deposits", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":1250}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(accountId))
                .andExpect(jsonPath("$.balancePaise").value(1250));

        assertBalance(accountId, 1250);
    }

    @Test
    void transfersFundsBetweenAccounts() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        deposit(sender, 1_000);

        mockMvc.perform(post("/transfers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + sender
                                + ",\"toAccountId\":" + recipient
                                + ",\"amountPaise\":350}"))
                .andExpect(status().is2xxSuccessful());

        assertBalance(sender, 650);
        assertBalance(recipient, 350);
    }

    @Test
    void refusesTransferThatWouldOverdrawSender() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        deposit(sender, 200);

        mockMvc.perform(post("/transfers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + sender
                                + ",\"toAccountId\":" + recipient
                                + ",\"amountPaise\":201}"))
                .andExpect(status().isConflict());

        assertBalance(sender, 200);
        assertBalance(recipient, 0);
    }

    @Test
    void repeatedIdempotencyKeyAppliesTransferOnlyOnce() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        deposit(sender, 1_000);
        String key = UUID.randomUUID().toString();
        String request = "{\"fromAccountId\":" + sender
                + ",\"toAccountId\":" + recipient
                + ",\"amountPaise\":350}";

        mockMvc.perform(post("/transfers")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(350));

        mockMvc.perform(post("/transfers")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(350));

        assertBalance(sender, 650);
        assertBalance(recipient, 350);
    }

    @Test
    void refusesDifferentTransferWithPreviouslyUsedIdempotencyKey() throws Exception {
        long sender = createAccount();
        long firstRecipient = createAccount();
        long secondRecipient = createAccount();
        deposit(sender, 1_000);
        String key = UUID.randomUUID().toString();

        mockMvc.perform(post("/transfers")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + sender
                                + ",\"toAccountId\":" + firstRecipient
                                + ",\"amountPaise\":350}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/transfers")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":" + sender
                                + ",\"toAccountId\":" + secondRecipient
                                + ",\"amountPaise\":350}"))
                .andExpect(status().isConflict());

        assertBalance(sender, 650);
        assertBalance(firstRecipient, 350);
        assertBalance(secondRecipient, 0);
    }

    @Test
    void concurrentTransfersConserveTheTotalBalance() throws Exception {
        long sender = createAccount();
        long recipient = createAccount();
        int transferCount = 40;
        long amountPerTransfer = 100;
        deposit(sender, transferCount * amountPerTransfer);

        ExecutorService executor = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AccountResponse>> results = new ArrayList<>();
        try {
            for (int i = 0; i < transferCount; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return walletService.transfer(sender, recipient, amountPerTransfer, null);
                }));
            }
            start.countDown();
            for (Future<AccountResponse> result : results) {
                org.junit.jupiter.api.Assertions.assertEquals(recipient,
                        result.get().id());
            }
        } finally {
            executor.shutdownNow();
        }

        long totalBalance = balanceOf(sender) + balanceOf(recipient);
        org.junit.jupiter.api.Assertions.assertEquals(transferCount * amountPerTransfer, totalBalance);
        assertBalance(sender, 0);
        assertBalance(recipient, transferCount * amountPerTransfer);
    }

    private long createAccount() throws Exception {
        MvcResult result = mockMvc.perform(post("/accounts"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return body.get("id").asLong();
    }

    private void deposit(long accountId, long amountPaise) throws Exception {
        mockMvc.perform(post("/accounts/{id}/deposits", accountId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":" + amountPaise + "}"))
                .andExpect(status().is2xxSuccessful());
    }

    private void assertBalance(long accountId, long expectedPaise) throws Exception {
        mockMvc.perform(get("/accounts/{id}/balance", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(expectedPaise));
    }

    private long balanceOf(long accountId) throws Exception {
        MvcResult result = mockMvc.perform(get("/accounts/{id}/balance", accountId))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("balancePaise").asLong();
    }
}
