package com.example.wallet.controller;

import com.example.wallet.dto.AccountResponse;
import com.example.wallet.dto.AmountRequest;
import com.example.wallet.dto.TransferRequest;
import com.example.wallet.service.WalletService;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping
public class WalletController {
    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse createAccount() {
        return walletService.createAccount();
    }

    @PostMapping("/accounts/{id}/deposits")
    public AccountResponse deposit(@PathVariable long id, @RequestBody AmountRequest request) {
        return walletService.deposit(id, request.amountPaise());
    }

    @PostMapping("/transfers")
    public AccountResponse transfer(@RequestBody TransferRequest request,
                                    @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return walletService.transfer(request.fromAccountId(), request.toAccountId(), request.amountPaise(),
                idempotencyKey);
    }

    @GetMapping("/accounts/{id}/balance")
    public AccountResponse balance(@PathVariable long id) {
        return walletService.getAccount(id);
    }
}
