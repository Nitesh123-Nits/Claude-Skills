package com.example.transfer;

import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferService {

    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final FraudClient fraudClient;

    public TransferService(AccountRepository accounts, TransferRepository transfers, FraudClient fraudClient) {
        this.accounts = accounts;
        this.transfers = transfers;
        this.fraudClient = fraudClient;
    }

    @Transactional
    public Transfer transfer(String requestId, Long fromId, Long toId, BigDecimal amount) {
        if (transfers.existsByRequestId(requestId)) {
            return transfers.findByRequestId(requestId);
        }
        Account from = accounts.findById(fromId).orElseThrow();
        Account to = accounts.findById(toId).orElseThrow();
        if (from.getBalance().compareTo(amount) < 0) {
            throw new InsufficientFundsException(fromId);
        }
        fraudClient.check(fromId, toId, amount);
        from.setBalance(from.getBalance().subtract(amount));
        to.setBalance(to.getBalance().add(amount));
        accounts.save(from);
        accounts.save(to);
        return transfers.save(new Transfer(requestId, fromId, toId, amount));
    }
}
