# Banking

A skill for backends that hold customer balances: ledgers, transfers, cards, interest, loans, end of day and reconciliation.

```
claude plugin marketplace add Nitesh123-Nits/Claude-Skills
claude plugin install banking@nitesh-domain-skills
```

Claude loads it by itself when a task touches balances, postings or payments. To call it directly, use `/banking:banking-backend`.

## Contents

- `SKILL.md`: ten ledger invariants, how to make and review a change, default decisions
- `references/`: nine topics, loaded only when a task needs them
- `assets/ledger/`: double-entry ledger template for PostgreSQL and Spring, tested in CI against a real database
- `scripts/scan_banking_risks.py`: finds suspicious lines in Java, Kotlin and SQL
- `evals/`: test cases for the skill itself

## Try it

- "Review `TransferService` for concurrency problems"
- "Design the ledger postings for a wallet top-up that can be refunded"
- "The IMPS call timed out and we marked the payment failed. Is that right?"

Regulatory notes (currently India) support engineering and are not legal advice.
