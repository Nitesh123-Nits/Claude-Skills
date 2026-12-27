# Contributing

## Layout

```
.claude-plugin/marketplace.json      lists every plugin
plugins/<domain>/
  .claude-plugin/plugin.json         name must match the marketplace entry
  README.md
  skills/<skill-name>/
    SKILL.md                         under 500 lines; when to use it is in the description
    references/                      one topic per file, listed in SKILL.md
    assets/ scripts/ evals/          optional
tests/<domain>/                      tests for the code the skill ships
```

## Adding a domain

1. Start from its row in [docs/domains.md](docs/domains.md).
2. Write the invariants first. If they would fit any application, the skill is not ready.
3. Add at least three cases in `evals/`, including one where a competent generalist goes wrong.
4. Add the plugin to `marketplace.json` and to the table in the README.

## Rules

- Write from public knowledge and your own understanding. **Never contribute an employer's code, schemas, names or internal documents.**
- No real customer, account or card data, not even in examples.
- Regulation, limits and dates need a primary source and the date checked. Country rules go into `references/region-<country>.md`.
- Code that is shipped has a test that fails when the code is broken.
- Explain why a rule exists. Claude applies a reason better than a command.

## Checks

```
python3 scripts/validate.py
python3 -m unittest discover -s tests/banking -p 'test_*.py'
mvn -f tests/banking/pom.xml test
tests/banking/check_tests_catch_bugs.sh
```

The Maven tests need PostgreSQL. **They drop and recreate the `public` schema**, so point them only at an empty database. Defaults: `jdbc:postgresql://localhost:5432/ledger_test`, user and password `postgres`. Override them with `LEDGER_DB_URL`, `LEDGER_DB_USER` and `LEDGER_DB_PASSWORD`.
