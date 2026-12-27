import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SKILL = ROOT / "plugins/banking/skills/banking-backend"
SCRIPT = SKILL / "scripts/scan_banking_risks.py"


def run(path, *args):
    return subprocess.run([sys.executable, str(SCRIPT), str(path), *args], capture_output=True, text=True)


def rules(source, name="A.java"):
    with tempfile.TemporaryDirectory() as folder:
        (Path(folder) / name).write_text(source)
        return [(f["rule"], f["line"]) for f in json.loads(run(folder, "--json").stdout)]


class ScannerTest(unittest.TestCase):
    def assert_flags(self, rule, source, name="A.java"):
        self.assertEqual([rule], [r for r, _ in rules(source, name)], source)

    def assert_clean(self, source, name="A.java"):
        self.assertEqual([], rules(source, name), source)

    def test_flags_each_risk(self):
        for rule, source in [
            ("float-money", "private double accountBalance;"),
            ("float-money", "val feeAmount: Double = x"),
            ("bigdecimal-from-double", "x = new BigDecimal(0.1);"),
            ("divide-without-rounding", "x = a.divide(BigDecimal.valueOf(365));"),
            ("bigdecimal-equals", "if (amount.equals(BigDecimal.ZERO)) {}"),
            ("ledger-mutation", 'jdbc.update("DELETE FROM ledger_entries WHERE id = ?");'),
            ("balance-read-modify-write", "a.setBalance(a.getBalance().subtract(x));"),
            ("sensitive-data-in-log", 'log.info("otp {}", otp);'),
            ("system-date-as-business-date", "var d = LocalDate.now();"),
            ("blind-retry", "@Retryable(maxAttempts = 3)"),
        ]:
            with self.subTest(source=source):
                self.assert_flags(rule, source)

    def test_flags_sql(self):
        self.assert_flags("float-money", "balance DOUBLE PRECISION NOT NULL,", "a.sql")
        self.assert_flags("ledger-mutation", "update posting set amount = 1;", "a.sql")

    def test_leaves_sound_code_alone(self):
        for source in [
            "private BigDecimal balance;", "private double latitude;", 'x = new BigDecimal("0.1");',
            "x = a.divide(b, 2, RoundingMode.HALF_EVEN);", "LocalDate.now(clock);",
            'log.info("journal {}", journalId);', "// double balance;",
            "private double balance; // banking-scan:ignore", 'jdbc.update("UPDATE ledger_account SET status = ?");',
        ]:
            with self.subTest(source=source):
                self.assert_clean(source)
        self.assert_clean("balance NUMERIC(19,4) NOT NULL,", "a.sql")

    def test_remote_call_only_inside_transaction(self):
        source = """class A {
  @Transactional
  void a() {
    repo.save(x);
    npciGateway.send("}");
    fraudClient.check(x);
    jdbcClient.sql(x);
  }
  void b() {
    npciGateway.send(x);
  }
}"""
        self.assertEqual([("remote-call-in-transaction", 5), ("remote-call-in-transaction", 6)], rules(source))

    def test_exit_codes(self):
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "A.java").write_text("var d = LocalDate.now();")
            self.assertEqual(0, run(folder).returncode)
            self.assertEqual(0, run(folder, "--fail-on", "high").returncode)
            self.assertEqual(1, run(folder, "--fail-on", "medium").returncode)
            self.assertEqual(2, run(Path(folder) / "missing").returncode)

    def test_own_ledger_template_is_clean(self):
        self.assertEqual("[]", run(SKILL / "assets", "--json").stdout.strip())


if __name__ == "__main__":
    unittest.main()
