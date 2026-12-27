# Finance

A skill for apps that arrange investments and insurance while others hold the assets: mutual funds, SIPs, metals, deposits, insurance.

```
claude plugin marketplace add Nitesh123-Nits/Claude-Skills
claude plugin install finance@nitesh-domain-skills
```

Claude loads it by itself when a task touches orders, units, mandates or providers. To call it directly, use `/finance:finance-backend`.

If your service keeps the customer balances itself, use [`banking`](../banking) for that part.

## Contents

- `SKILL.md`: ten invariants, how to make and review a change, default decisions
- `references/`: nine topics, loaded only when a task needs them
- `assets/investing/`: order state machine, redemptions and SIP scheduler for PostgreSQL and Spring, tested in CI against a real database
- `evals/`: test cases for the skill itself

## Try it

- "Review our SIP job, it debited some customers twice after a restart"
- "The gateway says paid, but the fund house rejected the order. What should happen?"
- "Design redemption for a mutual fund app"

Regulatory notes (currently India) support engineering. Nothing here is investment, tax or legal advice.
