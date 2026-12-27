---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

two riders reached same pickup today. flow: we find nearest rider with redis geo, send push, whoever calls POST /accept gets it. accept api does: if(job.riderId==null){job.riderId=me; save()}. postgres + spring boot. fix?
