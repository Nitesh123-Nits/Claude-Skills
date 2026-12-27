package com.example.investing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.investing.OrderEvent.Allotted;
import com.example.investing.OrderEvent.Expired;
import com.example.investing.OrderEvent.PaymentConfirmed;
import com.example.investing.OrderEvent.PaymentFailed;
import com.example.investing.OrderEvent.PlacementAccepted;
import com.example.investing.OrderEvent.PlacementRejected;
import com.example.investing.OrderEvent.PlacementStarted;
import com.example.investing.OrderEvent.RefundConfirmed;
import com.example.investing.RedemptionService.InsufficientUnitsException;
import com.example.investing.Transition.Outcome;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class InvestingTemplateTest {

    private static final String FUND = "FUND-A";
    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 12, 28);
    // 10,000.00 less 0.50 duty buys 399.980 units at 25.00
    private static final Allotted ALLOTMENT =
            new Allotted(new BigDecimal("399.980"), new BigDecimal("25.0000"), 50, TRADE_DATE);

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static OrderService orders;
    private static RedemptionService redemptions;
    private static SipScheduler sips;

    private final UUID investor = UUID.randomUUID();
    private int eventNumber;

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(
                    env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/skill_test"),
                    env("TEST_DB_USER", "postgres"), env("TEST_DB_PASSWORD", "postgres"));
        }
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean JdbcClient jdbcClient(DataSource ds) { return JdbcClient.create(ds); }
        @Bean OrderService orderService(JdbcClient jdbc) { return new OrderService(jdbc); }
        @Bean RedemptionService redemptionService(JdbcClient jdbc) { return new RedemptionService(jdbc); }
        @Bean SipScheduler sipScheduler(JdbcClient jdbc, OrderService o) { return new SipScheduler(jdbc, o); }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        orders = context.getBean(OrderService.class);
        redemptions = context.getBean(RedemptionService.class);
        sips = context.getBean(SipScheduler.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void freshSchema() throws Exception {
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        jdbc.execute(Files.readString(Path.of(System.getProperty("template.dir"), "schema.sql")));
    }

    @AfterEach
    void integrityChecksFindNothing() throws Exception {
        String sql = Files.readString(Path.of(System.getProperty("template.dir"), "integrity-checks.sql"));
        int checks = 0;
        for (String query : sql.split(";")) {
            if (query.contains("SELECT")) {
                assertEquals(List.of(), jdbc.queryForList(query));
                checks++;
            }
        }
        assertEquals(4, checks);
    }

    @Test
    void purchaseCreditsUnitsOnce() {
        UUID order = placedOrder();
        assertOutcome(Outcome.APPLIED, OrderStatus.ALLOTTED, orders.apply(order, "webhook", "a1", ALLOTMENT));
        assertOutcome(Outcome.IGNORED, OrderStatus.ALLOTTED, orders.apply(order, "webhook", "a1", ALLOTMENT));
        assertOutcome(Outcome.IGNORED, OrderStatus.ALLOTTED, orders.apply(order, "file", "row-7", ALLOTMENT));
        assertUnits("399.98");
    }

    @Test
    void sameAllotmentFromManySourcesAtOnceCreditsOnce() throws Exception {
        UUID order = placedOrder();
        List<Object> results = race(16, i -> orders.apply(order, "source-" + i, "a1", ALLOTMENT));
        assertEquals(1, count(results, Outcome.APPLIED), results.toString());
        assertEquals(15, count(results, Outcome.IGNORED), results.toString());
        assertUnits("399.98");
    }

    @Test
    void repeatedCreateReturnsTheSameOrder() throws Exception {
        List<Object> results = race(16, i -> orders.create(investor, "tap-1", FUND, 1_000_000, "INR"));
        assertEquals(1, results.stream().distinct().count(), results.toString());
        assertThrows(IllegalStateException.class, () -> orders.create(investor, "tap-1", FUND, 2_000_000, "INR"));
    }

    @Test
    void onlyOneWorkerMayCallTheProvider() throws Exception {
        UUID order = paidOrder();
        List<Object> results = race(8, i -> orders.apply(order, "worker", "w" + i, new PlacementStarted()));
        assertEquals(1, count(results, Outcome.APPLIED), results.toString());
    }

    @Test
    void allotmentMayOvertakeTheAcknowledgement() {
        UUID order = paidOrder();
        send(order, new PlacementStarted());
        assertOutcome(Outcome.APPLIED, OrderStatus.ALLOTTED, send(order, ALLOTMENT));
        assertOutcome(Outcome.IGNORED, OrderStatus.ALLOTTED, send(order, new PlacementAccepted()));
    }

    @Test
    void rejectionAfterPaymentOwesOneRefund() {
        UUID order = placedOrder();
        assertOutcome(Outcome.APPLIED, OrderStatus.REFUND_PENDING, send(order, new PlacementRejected()));
        assertOutcome(Outcome.IGNORED, OrderStatus.REFUND_PENDING, send(order, new PlacementRejected()));
        assertEquals(1_000_000L, jdbc.queryForObject("SELECT sum(amount_minor) FROM refund", Long.class));
        // Units for an order that we are refunding: must not be credited, must not be lost.
        assertOutcome(Outcome.CONFLICT, OrderStatus.REFUND_PENDING, send(order, ALLOTMENT));
        assertOutcome(Outcome.APPLIED, OrderStatus.REFUNDED, send(order, new RefundConfirmed()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM unit_transaction", Integer.class));
    }

    @Test
    void moneyArrivingAfterExpiryIsRefunded() {
        for (OrderEvent end : List.of(new Expired(), new PaymentFailed("p1"))) {
            UUID order = newOrder();
            send(order, end);
            assertOutcome(Outcome.APPLIED, OrderStatus.REFUND_PENDING, send(order, payment("late-" + order, 1_000_000)));
        }
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM refund", Integer.class));
    }

    @Test
    void secondPaymentAndWrongAmountsAreConflicts() {
        UUID order = newOrder();
        assertOutcome(Outcome.CONFLICT, OrderStatus.CREATED, send(order, payment("p1", 100)));
        assertOutcome(Outcome.APPLIED, OrderStatus.PAID, send(order, payment("p2", 1_000_000)));
        assertOutcome(Outcome.IGNORED, OrderStatus.PAID, send(order, payment("p2", 1_000_000)));
        assertOutcome(Outcome.IGNORED, OrderStatus.PAID, send(order, new PaymentFailed("p1")));
        assertOutcome(Outcome.CONFLICT, OrderStatus.PAID, send(order, payment("p3", 1_000_000)));

        send(order, new PlacementStarted());
        assertOutcome(Outcome.CONFLICT, OrderStatus.PLACING, send(order,
                new Allotted(new BigDecimal("3999.80"), new BigDecimal("25"), 50, TRADE_DATE)));
        send(order, ALLOTMENT);
        assertOutcome(Outcome.CONFLICT, OrderStatus.ALLOTTED, send(order,
                new Allotted(new BigDecimal("399.970"), new BigDecimal("25"), 75, TRADE_DATE)));
        assertUnits("399.98");
    }

    @Test
    void concurrentRedemptionsCannotOversell() throws Exception {
        send(placedOrder(), ALLOTMENT);
        List<Object> results = race(16, i -> redemptions.request(investor, FUND, "r" + i, new BigDecimal("100")));
        assertEquals(3, results.stream().filter(UUID.class::isInstance).count(), results.toString());
        assertEquals(13, results.stream().filter(InsufficientUnitsException.class::isInstance).count(), results.toString());
    }

    @Test
    void redemptionSettlesOrReturnsUnits() {
        send(placedOrder(), ALLOTMENT);
        UUID sold = redemptions.request(investor, FUND, "r1", new BigDecimal("100"));
        assertEquals(sold, redemptions.request(investor, FUND, "r1", new BigDecimal("100.000")));
        assertUnits("399.98"); // still owned until settled
        assertTrue(redemptions.settle(sold, new BigDecimal("26"), TRADE_DATE));
        assertFalse(redemptions.settle(sold, new BigDecimal("26"), TRADE_DATE));
        assertThrows(IllegalStateException.class, () -> redemptions.reject(sold));
        assertUnits("299.98");

        UUID refused = redemptions.request(investor, FUND, "r2", new BigDecimal("299.98"));
        assertTrue(redemptions.reject(refused));
        redemptions.request(investor, FUND, "r3", new BigDecimal("299.98"));
    }

    @Test
    void sipKeepsItsDayAcrossShortMonths() {
        assertEquals(LocalDate.of(2027, 2, 28), SipScheduler.nextDue(LocalDate.of(2027, 1, 31), 31));
        assertEquals(LocalDate.of(2027, 3, 31), SipScheduler.nextDue(LocalDate.of(2027, 2, 28), 31));
        assertEquals(LocalDate.of(2028, 2, 29), SipScheduler.nextDue(LocalDate.of(2028, 1, 30), 30));
        assertEquals(LocalDate.of(2027, 1, 5), SipScheduler.nextDue(LocalDate.of(2026, 12, 5), 5));
    }

    @Test
    void sipMovesOffHolidaysAndDoesNotCatchUpOldDebits() {
        jdbc.update("INSERT INTO market_holiday VALUES (DATE '2027-01-11')");
        // 10 January 2027 is a Sunday, and the Monday is a holiday.
        UUID plan = plan(10, LocalDate.of(2026, 11, 10), LocalDate.of(2027, 1, 31));
        LocalDate today = LocalDate.of(2027, 1, 10);
        assertEquals(1, sips.run(today, today, 10));
        assertEquals(0, sips.run(today, today, 10));
        assertEquals(List.of("2026-11-10 MISSED", "2026-12-10 MISSED", "2027-01-12 ORDERED"), jdbc.queryForList(
                "SELECT execution_date || ' ' || status FROM sip_instalment ORDER BY due_date", String.class));
        assertEquals(1, orderCount());
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM sip_plan WHERE id = ?", String.class, plan));
    }

    @Test
    void parallelSchedulersCreateEachInstalmentOnce() throws Exception {
        LocalDate due = LocalDate.of(2027, 1, 5);
        for (int i = 0; i < 40; i++) {
            plan(5, due, LocalDate.of(2030, 1, 1));
        }
        List<Object> results = race(8, i -> {
            int handled = 0;
            for (int batch = sips.run(due, due, 5); batch > 0; batch = sips.run(due, due, 5)) {
                handled += batch;
            }
            return handled;
        });
        assertTrue(results.stream().allMatch(Integer.class::isInstance), results.toString());
        assertEquals(40, results.stream().mapToInt(Integer.class::cast).sum());
        assertEquals(40, orderCount());
    }

    @Test
    void historyCannotBeEdited() {
        send(placedOrder(), ALLOTMENT);
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE unit_transaction SET units = 1"));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM order_event"));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE holding SET reserved_units = units + 1"));
    }

    private UUID newOrder() {
        return orders.create(investor, UUID.randomUUID().toString(), FUND, 1_000_000, "INR");
    }

    private UUID paidOrder() {
        UUID order = newOrder();
        assertOutcome(Outcome.APPLIED, OrderStatus.PAID, send(order, payment("pay-" + order, 1_000_000)));
        return order;
    }

    private UUID placedOrder() {
        UUID order = paidOrder();
        send(order, new PlacementStarted());
        assertOutcome(Outcome.APPLIED, OrderStatus.PLACED, send(order, new PlacementAccepted()));
        return order;
    }

    private Transition send(UUID order, OrderEvent event) {
        return orders.apply(order, "test", "e" + eventNumber++, event);
    }

    private static PaymentConfirmed payment(String id, long amount) {
        return new PaymentConfirmed(id, amount, "INR");
    }

    private UUID plan(int anchorDay, LocalDate nextDue, LocalDate endDate) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sip_plan (id, investor_id, instrument_id, amount_minor, currency, anchor_day, next_due, end_date)
                VALUES (?, ?, ?, 500000, 'INR', ?, ?, ?)""", id, investor, FUND, anchorDay, nextDue, endDate);
        return id;
    }

    private static int orderCount() {
        return jdbc.queryForObject("SELECT count(*) FROM investment_order", Integer.class);
    }

    private void assertUnits(String expected) {
        BigDecimal units = jdbc.queryForObject("SELECT units FROM holding WHERE investor_id = ?", BigDecimal.class, investor);
        assertEquals(0, new BigDecimal(expected).compareTo(units), "units were " + units);
    }

    private static void assertOutcome(Outcome outcome, OrderStatus status, Transition actual) {
        assertEquals(new Transition(outcome, status), actual);
    }

    private static long count(List<Object> results, Outcome outcome) {
        return results.stream().filter(r -> r instanceof Transition t && t.outcome() == outcome).count();
    }

    private interface Attempt { Object run(int index) throws Exception; }

    /** Starts all attempts together; returns each result, or the exception it failed with. */
    private static List<Object> race(int attempts, Attempt attempt) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(attempts)) {
            for (int i = 0; i < attempts; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return attempt.run(index);
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
