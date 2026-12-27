package com.example.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.ledger.LedgerException.Reason;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class LedgerTemplateTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 28);

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static PostingService postings;
    private static HoldService holds;
    private static TransactionTemplate tx;

    private UUID settlement;
    private UUID alice;
    private UUID bob;

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(
                    env("LEDGER_DB_URL", "jdbc:postgresql://localhost:5432/ledger_test"),
                    env("LEDGER_DB_USER", "postgres"), env("LEDGER_DB_PASSWORD", "postgres"));
        }
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean JdbcClient jdbcClient(DataSource ds) { return JdbcClient.create(ds); }
        @Bean PostingService postingService(JdbcClient jdbc) { return new PostingService(jdbc); }
        @Bean HoldService holdService(JdbcClient jdbc, PostingService p) { return new HoldService(jdbc, p); }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        postings = context.getBean(PostingService.class);
        holds = context.getBean(HoldService.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void freshLedger() throws Exception {
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        jdbc.execute(Files.readString(Path.of(System.getProperty("ledger.dir"), "schema.sql")));
        jdbc.update("INSERT INTO business_day (business_date) VALUES (?)", TODAY);
        settlement = account("SETTLEMENT", "INR", "DEBIT", false);
        alice = account("ALICE", "INR", "CREDIT", true);
        bob = account("BOB", "INR", "CREDIT", true);
        postings.post(command("fund-alice", settlement, alice, 1_000));
        postings.post(command("fund-bob", settlement, bob, 1_000));
    }

    @AfterEach
    void integrityChecksFindNothing() throws Exception {
        String sql = Files.readString(Path.of(System.getProperty("ledger.dir"), "integrity-checks.sql"));
        int checks = 0;
        for (String query : sql.split(";")) {
            if (query.contains("SELECT")) {
                assertEquals(List.of(), jdbc.queryForList(query));
                checks++;
            }
        }
        assertEquals(3, checks);
    }

    @Test
    void transferMovesMoneyOnce() {
        PostedJournal journal = postings.post(command("t1", alice, bob, 300));
        assertEquals(700, balance(alice));
        assertEquals(1_300, balance(bob));
        assertEquals(TODAY, journal.businessDate());

        PostedJournal retry = postings.post(command("t1", alice, bob, 300));
        assertTrue(retry.replayed());
        assertEquals(journal.journalId(), retry.journalId());
        assertEquals(700, balance(alice));
    }

    @Test
    void sameKeyWithDifferentPayloadIsRejected() {
        postings.post(command("t1", alice, bob, 300));
        assertReason(Reason.IDEMPOTENCY_KEY_REUSED, () -> postings.post(command("t1", alice, bob, 301)));
    }

    @Test
    void concurrentDuplicatesBookOneJournal() throws Exception {
        List<Object> results = race(16, i -> postings.post(command("same", alice, bob, 100)));
        assertEquals(1, results.stream().filter(r -> r instanceof PostedJournal p && !p.replayed()).count());
        assertEquals(15, results.stream().filter(r -> r instanceof PostedJournal p && p.replayed()).count());
        assertEquals(900, balance(alice));
    }

    @Test
    void concurrentDebitsCannotOverdraw() throws Exception {
        List<Object> results = race(16, i -> postings.post(command("w" + i, alice, bob, 100)));
        assertEquals(10, results.stream().filter(PostedJournal.class::isInstance).count());
        assertEquals(6, results.stream()
                .filter(r -> r instanceof LedgerException e && e.reason() == Reason.INSUFFICIENT_FUNDS).count());
        assertEquals(0, balance(alice));
    }

    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        for (int round = 0; round < 10; round++) {
            int r = round;
            List<Object> results = race(16, i -> postings.post(i % 2 == 0
                    ? command("x" + r + "-" + i, alice, bob, 10) : command("x" + r + "-" + i, bob, alice, 10)));
            assertTrue(results.stream().allMatch(PostedJournal.class::isInstance), results.toString());
        }
        assertEquals(1_000, balance(alice));
        assertEquals(1_000, balance(bob));
    }

    @Test
    void reversalMirrorsOnceOnly() {
        UUID original = postings.post(command("t1", alice, bob, 300)).journalId();
        UUID reversal = postings.reverse(original, "ops", "r1", "Wrong beneficiary").journalId();
        assertEquals(1_000, balance(alice));
        assertEquals(1_000, balance(bob));
        assertTrue(postings.reverse(original, "ops", "r1", "Wrong beneficiary").replayed());
        assertReason(Reason.NOT_REVERSIBLE, () -> postings.reverse(original, "ops", "r2", "Again"));
        assertReason(Reason.NOT_REVERSIBLE, () -> postings.reverse(reversal, "ops", "r3", "Undo"));
    }

    @Test
    void holdReducesAvailableNotLedgerBalance() {
        UUID hold = holds.place(alice, 800, "auth-1", tomorrow());
        assertEquals(hold, holds.place(alice, 800, "auth-1", tomorrow()));
        assertEquals(1_000, balance(alice));
        assertReason(Reason.INSUFFICIENT_FUNDS, () -> postings.post(command("t1", alice, bob, 300)));

        holds.capture(hold, 500, settlement, "cards");
        assertEquals(500, balance(alice));
        assertTrue(holds.capture(hold, 500, settlement, "cards").replayed());
        assertReason(Reason.IDEMPOTENCY_KEY_REUSED, () -> holds.capture(hold, 400, settlement, "cards"));
        assertReason(Reason.HOLD_NOT_ACTIVE, () -> holds.release(hold));
        postings.post(command("t2", alice, bob, 500)); // the uncaptured 300 is free again
        assertEquals(0, balance(alice));
    }

    @Test
    void concurrentCapturesAndTransfersStayConsistent() throws Exception {
        UUID hold = holds.place(alice, 200, "auth-1", tomorrow());
        List<Object> results = race(16, i -> i % 2 == 0
                ? holds.capture(hold, 200, bob, "cards") : postings.post(command("b" + i, bob, alice, 10)));
        assertTrue(results.stream().allMatch(PostedJournal.class::isInstance), results.toString());
        assertEquals(1_000 - 200 + 80, balance(alice));
    }

    @Test
    void frozenAccountAcceptsCreditsOnly() {
        jdbc.update("UPDATE ledger_account SET status = 'DEBIT_FROZEN' WHERE id = ?", alice);
        postings.post(command("in", bob, alice, 10));
        assertReason(Reason.ACCOUNT_NOT_OPERABLE, () -> postings.post(command("out", alice, bob, 10)));
    }

    @Test
    void multiCurrencyJournalBalancesPerCurrency() {
        UUID usdPosition = account("FX_USD", "USD", "DEBIT", false);
        UUID inrPosition = account("FX_INR", "INR", "DEBIT", false);
        UUID aliceUsd = account("ALICE_USD", "USD", "CREDIT", true);
        postings.post(new PostJournalCommand("test", "fx", "FX", null, "Buy USD", List.of(
                new PostingLine(alice, Side.DEBIT, 900, "INR"), new PostingLine(inrPosition, Side.CREDIT, 900, "INR"),
                new PostingLine(usdPosition, Side.DEBIT, 10, "USD"), new PostingLine(aliceUsd, Side.CREDIT, 10, "USD"))));
        assertEquals(10, balance(aliceUsd));
        assertReason(Reason.CURRENCY_MISMATCH, () -> postings.post(new PostJournalCommand("test", "bad", "T", null, "x",
                List.of(new PostingLine(alice, Side.DEBIT, 1, "USD"), new PostingLine(aliceUsd, Side.CREDIT, 1, "USD")))));
        assertThrows(IllegalArgumentException.class, () -> new PostJournalCommand("test", "bad", "T", null, "x",
                List.of(new PostingLine(alice, Side.DEBIT, 1, "INR"), new PostingLine(aliceUsd, Side.CREDIT, 1, "USD"))));
    }

    @Test
    void databaseRejectsWhatTheServiceWouldNeverDo() {
        UUID booked = postings.post(command("t1", alice, bob, 300)).journalId();
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE posting SET amount_minor = 1"));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM journal WHERE id = ?", booked));
        assertThrows(DataAccessException.class, () -> jdbc.execute("TRUNCATE posting CASCADE"));
        assertThrows(DataAccessException.class, () -> rawPosting(booked, alice, "DEBIT", 1), "late posting");
        assertThrows(Exception.class, () -> tx.executeWithoutResult(s -> rawJournal()), "journal without postings");
        assertThrows(Exception.class, () -> tx.executeWithoutResult(s -> {
            UUID id = rawJournal();
            rawPosting(id, alice, "DEBIT", 5);
            rawPosting(id, bob, "CREDIT", 4);
        }), "unbalanced journal");
        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE ledger_account SET balance_minor = -1 WHERE id = ?", alice));
    }

    @Test
    void dateRollWaitsForPostingsInFlight() throws Exception {
        CountDownLatch posted = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<LocalDate> posting = pool.submit(() -> tx.execute(s -> {
                PostedJournal journal = postings.post(command("late", alice, bob, 1));
                posted.countDown();
                await(finish);
                return journal.businessDate();
            }));
            posted.await();
            Future<Integer> roll = pool.submit(
                    () -> jdbc.update("UPDATE business_day SET business_date = business_date + 1"));
            Thread.sleep(300);
            assertFalse(roll.isDone(), "the roll must wait for the open posting");
            finish.countDown();
            assertEquals(TODAY, posting.get());
            assertEquals(1, roll.get());
        }
        assertEquals(TODAY.plusDays(1), postings.post(command("next", alice, bob, 1)).businessDate());
    }

    private interface Attempt { Object run(int index) throws Exception; }

    /** Starts all attempts together; returns each result, or the exception it failed with. */
    private static List<Object> race(int attempts, Attempt attempt) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(attempts)) {
            for (int i = 0; i < attempts; i++) {
                int index = i;
                Callable<Object> task = () -> {
                    start.await();
                    try {
                        return attempt.run(index);
                    } catch (Exception e) {
                        return e;
                    }
                };
                futures.add(pool.submit(task));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant tomorrow() {
        return Instant.now().plus(Duration.ofDays(1));
    }

    private static PostJournalCommand command(String key, UUID debit, UUID credit, long amount) {
        return new PostJournalCommand("test", key, "TRANSFER", null, "Test", List.of(
                new PostingLine(debit, Side.DEBIT, amount, "INR"),
                new PostingLine(credit, Side.CREDIT, amount, "INR")));
    }

    private static UUID account(String code, String currency, String normalSide, boolean enforceFloor) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account (id, code, currency, normal_side, enforce_floor) VALUES (?,?,?,?,?)",
                id, code, currency, normalSide, enforceFloor);
        return id;
    }

    private static long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance_minor FROM ledger_account WHERE id = ?", Long.class, id);
    }

    private static UUID rawJournal() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO journal (id, client_id, idempotency_key, request_hash, type, business_date, value_date, narrative)
                VALUES (?, 'raw', ?, '', 'RAW', ?, ?, '')""", id, id.toString(), TODAY, TODAY);
        return id;
    }

    private static void rawPosting(UUID journal, UUID account, String side, long amount) {
        jdbc.update("""
                INSERT INTO posting (journal_id, account_id, currency, side, amount_minor, balance_after_minor)
                VALUES (?, ?, 'INR', ?, ?, 0)""", journal, account, side, amount);
    }

    private static void assertReason(Reason expected, Executable action) {
        assertEquals(expected, assertThrows(LedgerException.class, action).reason());
    }
}
