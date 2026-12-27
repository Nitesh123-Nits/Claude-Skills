# E-commerce

A skill for shops and marketplaces: stock, pricing, cart, checkout, coupons, orders, returns, refunds and seller payouts.

```
claude plugin marketplace add Nitesh123-Nits/Claude-Skills
claude plugin install ecommerce@nitesh-domain-skills
```

Claude loads it by itself when a task touches stock, prices, checkout or orders. To call it directly, use `/ecommerce:ecommerce-backend`.

## Contents

- `SKILL.md`: ten invariants, how to make and review a change, default decisions
- `references/`: nine topics, loaded only when a task needs them
- `assets/shop/`: stock reservation, checkout, coupons, returns and price history for PostgreSQL and Spring, tested in CI against a real database
- `evals/`: test cases for the skill itself

## Try it

- "We oversold during yesterday's sale. Review the stock code"
- "Design partial refunds for orders with a coupon"
- "How do we handle 50,000 people buying 500 phones at noon?"

Regulatory notes (currently India) support engineering and are not legal or tax advice.
