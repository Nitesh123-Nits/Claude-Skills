# Claude Skills by domain

[![CI](https://github.com/Nitesh123-Nits/Claude-Skills/actions/workflows/ci.yml/badge.svg)](https://github.com/Nitesh123-Nits/Claude-Skills/actions/workflows/ci.yml)

Open source [Claude skills](https://code.claude.com/docs/en/skills) that teach Claude how a *kind of business* works, so that it writes and reviews backend code the way an engineer from that domain would.

A coding assistant already knows Spring Boot. It does not automatically know that a payment timeout is not a failure, that the last seat and the last biryani are different problems, or that a bank never edits a booked entry. That knowledge is what these skills carry.

## Skills

| Domain | Plugin | Status |
|---|---|---|
| Banking: ledgers, payments, cards, interest, loans | [`banking`](plugins/banking) | **Available** (0.1.0) |
| Financial apps: investments, mutual funds, SIPs, insurance | [`finance`](plugins/finance) | **Available** (0.1.0) |
| E-commerce: stock, pricing, checkout, orders, returns | [`ecommerce`](plugins/ecommerce) | **Available** (0.1.0) |
| Delivery and logistics: parcels, dispatch, tracking, proof, cash | [`delivery`](plugins/delivery) | **Available** (0.1.0) |
| Food delivery: restaurants, live orders, riders, batching | `food-delivery` | Planned |
| General applications: the foundations every backend shares | `foundations` | Planned |

[How the domains differ](docs/domains.md) explains why these are separate skills and not one big one.

## Install

**Claude Code**

```
claude plugin marketplace add Nitesh123-Nits/Claude-Skills
claude plugin install banking@nitesh-domain-skills
claude plugin install finance@nitesh-domain-skills
claude plugin install ecommerce@nitesh-domain-skills
claude plugin install delivery@nitesh-domain-skills
```

**One project, shared with your team**: copy the skill folder into the repository and commit it.

```
git clone --depth 1 https://github.com/Nitesh123-Nits/Claude-Skills /tmp/claude-skills
mkdir -p .claude/skills
cp -r /tmp/claude-skills/plugins/banking/skills/banking-backend .claude/skills/
```

Each skill folder is self-contained, so copying it is enough. Claude reads the short `SKILL.md` when a task matches, and opens a reference file only when the task needs it.

## What makes a skill good enough to be here

- It states **invariants**: what must never happen in this domain, and why.
- It gives **decisions with trade-offs**, not a list of technologies.
- Code it ships is **run in CI**. The ledger, investment order, shop and parcel templates are tested on a real PostgreSQL with concurrent requests, and CI breaks them on purpose to prove that the tests notice.
- Facts that change, such as regulation, carry a **source and the date they were checked**.

## Contributing

New domains, corrections from people who run these systems, and region files for other countries are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE). This is a personal open source project, not affiliated with Anthropic or any bank. Nothing here is legal, regulatory or financial advice.
