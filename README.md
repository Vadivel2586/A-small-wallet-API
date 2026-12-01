# Small Wallet API

A small Spring Boot REST API for accounts and transfers. Account balances are stored as integer paise (`long`), so the service does not use floating-point money values. Transfers are checked atomically and are rejected if the sender does not have enough funds.

## Run

Requires Java 17+ and Maven. Start the API with:

```sh
mvn spring-boot:run
```

Run the tests with:

```sh
mvn test
```

The API listens on `http://localhost:8080`.

## Endpoints

Create an account (starts with a zero balance):

```sh
curl -X POST http://localhost:8080/accounts
```

Deposit 1,250 paise (₹12.50) into account 1:

```sh
curl -X POST http://localhost:8080/accounts/1/deposits \
  -H 'Content-Type: application/json' \
  -d '{"amountPaise":1250}'
```

Transfer 500 paise from account 1 to account 2:

```sh
curl -X POST http://localhost:8080/transfers \
  -H 'Idempotency-Key: transfer-123' \
  -H 'Content-Type: application/json' \
  -d '{"fromAccountId":1,"toAccountId":2,"amountPaise":500}'
```

`Idempotency-Key` is optional. Repeating a successful transfer with the same key and request returns its original response without moving money again. Reusing a key for a different request returns HTTP 409. Accounts and idempotency records are stored in the local H2 database at `./data/wallet.mv.db` and survive application restarts.

Read an account's balance:

```sh
curl http://localhost:8080/accounts/1/balance
```

Amounts must be positive whole-number paise. Transfers that would overdraw an account are refused with HTTP 409 Conflict.

## Storage and tradeoff

The API uses a local file-based H2 database. Mutations use database transactions and synchronized service operations so concurrent requests in the running application cannot lose balance updates or apply the same idempotency key twice. A multi-instance deployment would need database-level per-account locking or serializable transactions.

The test suite includes concurrent transfers that check the total balance remains constant, plus a restart test that reopens the database and verifies both balances and idempotency records survived.

## Project structure

- `controller` — REST endpoints
- `service` — wallet operations and balance rules
- `dto` — API request and response records
- `exception` — domain exceptions and HTTP error mapping
- `WalletApplication` — Spring Boot entry point
