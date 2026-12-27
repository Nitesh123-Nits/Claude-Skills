---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

our imps payout call gets a read timeout sometimes. right now we catch it, mark the payout FAILED and credit the customer's account back so they aren't stuck. ops says we lost about 3 lakh last month. what should i change? spring boot + postgres
