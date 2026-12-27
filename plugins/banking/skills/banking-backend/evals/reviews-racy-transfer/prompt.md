---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

Can you review this transfer service before I merge it? Entities have no version field and there is no unique constraint on request_id yet. We run 4 pods on Postgres.

Input files: TransferService.java
