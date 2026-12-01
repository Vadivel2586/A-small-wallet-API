package com.example.wallet.service;

import com.example.wallet.dto.AccountResponse;
import com.example.wallet.exception.AccountNotFoundException;
import com.example.wallet.exception.IdempotencyKeyConflictException;
import com.example.wallet.exception.InsufficientFundsException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;

@Service
public class WalletService {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public WalletService(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    public synchronized AccountResponse createAccount() {
        return transactionTemplate.execute(status -> {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            PreparedStatementCreator statement = connection -> {
                PreparedStatement preparedStatement = connection.prepareStatement(
                        "INSERT INTO accounts (balance_paise) VALUES (0)", Statement.RETURN_GENERATED_KEYS);
                return preparedStatement;
            };
            jdbcTemplate.update(statement, keyHolder);
            Number id = keyHolder.getKey();
            if (id == null) {
                throw new IllegalStateException("Database did not return a new account ID");
            }
            return new AccountResponse(id.longValue(), 0L);
        });
    }

    public synchronized AccountResponse deposit(long accountId, Long amountPaise) {
        requirePositiveAmount(amountPaise);
        return transactionTemplate.execute(status -> {
            long balance = getBalance(accountId);
            long newBalance = Math.addExact(balance, amountPaise);
            jdbcTemplate.update("UPDATE accounts SET balance_paise = ? WHERE id = ?", newBalance, accountId);
            return new AccountResponse(accountId, newBalance);
        });
    }

    public synchronized AccountResponse transfer(Long fromAccountId, Long toAccountId, Long amountPaise,
                                                  String idempotencyKey) {
        if (fromAccountId == null || toAccountId == null) {
            throw new IllegalArgumentException("Both account IDs are required");
        }
        requirePositiveAmount(amountPaise);
        validateIdempotencyKey(idempotencyKey);
        if (fromAccountId.equals(toAccountId)) {
            throw new IllegalArgumentException("Source and destination accounts must differ");
        }

        return transactionTemplate.execute(status -> {
            TransferDetails requested = new TransferDetails(fromAccountId, toAccountId, amountPaise);
            if (idempotencyKey != null) {
                IdempotentTransfer previous = findIdempotentTransfer(idempotencyKey);
                if (previous != null) {
                    if (!previous.request().equals(requested)) {
                        throw new IdempotencyKeyConflictException(idempotencyKey);
                    }
                    return previous.response();
                }
            }

            long fromBalance = getBalance(fromAccountId);
            long toBalance = getBalance(toAccountId);
            if (fromBalance < amountPaise) {
                throw new InsufficientFundsException(fromAccountId);
            }
            long newToBalance = Math.addExact(toBalance, amountPaise);
            jdbcTemplate.update("UPDATE accounts SET balance_paise = ? WHERE id = ?",
                    fromBalance - amountPaise, fromAccountId);
            jdbcTemplate.update("UPDATE accounts SET balance_paise = ? WHERE id = ?", newToBalance, toAccountId);

            AccountResponse response = new AccountResponse(toAccountId, newToBalance);
            if (idempotencyKey != null) {
                jdbcTemplate.update("""
                                INSERT INTO transfer_idempotency
                                    (idempotency_key, from_account_id, to_account_id, amount_paise, response_balance_paise)
                                VALUES (?, ?, ?, ?, ?)
                                """,
                        idempotencyKey, fromAccountId, toAccountId, amountPaise, newToBalance);
            }
            return response;
        });
    }

    public synchronized AccountResponse getAccount(long accountId) {
        return new AccountResponse(accountId, getBalance(accountId));
    }

    private IdempotentTransfer findIdempotentTransfer(String key) {
        List<IdempotentTransfer> matches = jdbcTemplate.query("""
                        SELECT from_account_id, to_account_id, amount_paise, response_balance_paise
                        FROM transfer_idempotency WHERE idempotency_key = ?
                        """,
                IDEMPOTENT_TRANSFER_ROW_MAPPER, key);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private long getBalance(long accountId) {
        List<Long> balances = jdbcTemplate.query("SELECT balance_paise FROM accounts WHERE id = ?",
                (resultSet, rowNumber) -> resultSet.getLong("balance_paise"), accountId);
        if (balances.isEmpty()) {
            throw new AccountNotFoundException(accountId);
        }
        return balances.get(0);
    }

    private static void requirePositiveAmount(Long amountPaise) {
        if (amountPaise == null || amountPaise <= 0) {
            throw new IllegalArgumentException("amountPaise must be a positive integer");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key != null && key.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key must not be blank");
        }
        if (key != null && key.length() > 255) {
            throw new IllegalArgumentException("Idempotency-Key must be at most 255 characters");
        }
    }

    private static final RowMapper<IdempotentTransfer> IDEMPOTENT_TRANSFER_ROW_MAPPER = (resultSet, rowNumber) ->
            new IdempotentTransfer(
                    new TransferDetails(resultSet.getLong("from_account_id"),
                            resultSet.getLong("to_account_id"), resultSet.getLong("amount_paise")),
                    new AccountResponse(resultSet.getLong("to_account_id"),
                            resultSet.getLong("response_balance_paise")));

    private record TransferDetails(Long fromAccountId, Long toAccountId, Long amountPaise) {}

    private record IdempotentTransfer(TransferDetails request, AccountResponse response) {}
}
