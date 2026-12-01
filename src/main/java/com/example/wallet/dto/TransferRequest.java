package com.example.wallet.dto;

public record TransferRequest(Long fromAccountId, Long toAccountId, Long amountPaise) {
}
