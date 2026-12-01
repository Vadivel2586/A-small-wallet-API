package com.example.wallet.exception;

public class InsufficientFundsException extends RuntimeException {
    public InsufficientFundsException(long accountId) {
        super("Insufficient funds in account " + accountId);
    }
}
