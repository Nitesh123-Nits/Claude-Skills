# Delivery

A skill for logistics backends: parcels, scans and tracking, dispatch, proof of delivery, failed attempts, returns, cash on delivery and carrier integrations.

```
claude plugin marketplace add Nitesh123-Nits/Claude-Skills
claude plugin install delivery@nitesh-domain-skills
```

Claude loads it by itself when a task touches parcels, couriers or tracking. To call it directly, use `/delivery:delivery-backend`.

## Contents

- `SKILL.md`: ten invariants, how to make and review a change, default decisions
- `references/`: ten topics, loaded only when a task needs them
- `assets/parcels/`: scan processing, dispatch, cash and position template for PostgreSQL and Spring, tested in CI against a real database
- `evals/`: test cases for the skill itself

## Try it

- "Parcels jump from delivered back to in transit. Find out why"
- "Design an offline-first courier app API"
- "Two couriers got the same pickup. Review the assignment code"

Regulatory notes (currently India) support engineering and are not legal advice.
