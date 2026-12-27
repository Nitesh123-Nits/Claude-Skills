---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

I'm writing the purchase API for equity mutual funds in India. On payment success I take latest NAV from our nav table, units = amount / nav, add to holdings and return SUCCESS with units to app. Payment came at 2:50pm so same day NAV right? Write the service method in Spring
