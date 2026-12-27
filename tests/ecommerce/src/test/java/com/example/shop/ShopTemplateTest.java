package com.example.shop;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.shop.OrderService.PaymentOutcome;
import com.example.shop.OrderService.PlaceOrder;
import com.example.shop.ShopException.Reason;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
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

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ShopTemplateTest {

    private static final Instant NOW = Instant.parse("2027-01-05T10:00:00Z");
    private static final Instant LATER = NOW.plus(Duration.ofMinutes(16));

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static OrderService orders;
    private static ReturnService returns;
    private static PriceBook prices;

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
        @Bean PriceBook priceBook(JdbcClient jdbc) { return new PriceBook(jdbc); }
        @Bean OrderService orderService(JdbcClient jdbc, PriceBook p) {
            return new OrderService(jdbc, p, Duration.ofMinutes(15));
        }
        @Bean ReturnService returnService(JdbcClient jdbc) { return new ReturnService(jdbc); }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        orders = context.getBean(OrderService.class);
        returns = context.getBean(ReturnService.class);
        prices = context.getBean(PriceBook.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void freshShop() throws Exception {
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        jdbc.execute(Files.readString(Path.of(System.getProperty("template.dir"), "schema.sql")));
        product("A", 1_000, 10);
        product("B", 333, 1_000);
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
        assertEquals(5, checks);
    }

    @Test
    void flashSaleNeverOversells() throws Exception {
        List<Object> results = race(32, i -> orders.place(basket(Map.of("A", 1), 1_000), NOW));
        assertEquals(10, results.stream().filter(UUID.class::isInstance).count(), results.toString());
        assertEquals(22, refused(results, Reason.OUT_OF_STOCK), results.toString());
    }

    @Test
    void basketsInAnyOrderDoNotDeadlock() throws Exception {
        List<String> skus = IntStream.range(0, 12).mapToObj(i -> "P" + i).toList();
        skus.forEach(sku -> product(sku, 100, 10_000));
        for (int round = 0; round < 10; round++) {
            List<Object> results = race(16, i -> {
                List<String> shuffled = new ArrayList<>(skus);
                Collections.shuffle(shuffled);
                Map<String, Integer> quantities = new LinkedHashMap<>();
                shuffled.subList(0, 6).forEach(sku -> quantities.put(sku, 1));
                return orders.place(basket(quantities, 600), NOW);
            });
            assertTrue(results.stream().allMatch(UUID.class::isInstance), results.toString());
        }
    }

    @Test
    void oneMissingItemReservesNothing() {
        assertReason(Reason.OUT_OF_STOCK, () -> orders.place(basket(Map.of("A", 11, "B", 1), 11_333), NOW));
        assertEquals(0, number("SELECT sum(reserved) FROM stock"));
        assertEquals(0, number("SELECT count(*) FROM shop_order"));
    }

    @Test
    void repeatedCheckoutIsOneOrder() throws Exception {
        coupon(100, 0, 50);
        for (int round = 0; round < 10; round++) {
            PlaceOrder request = new PlaceOrder(UUID.randomUUID(), "c1", Map.of("B", 2), "SAVE", 566);
            List<Object> results = race(16, i -> orders.place(request, NOW));
            assertEquals(1, results.stream().distinct().count(), results.toString());
            assertTrue(results.get(0) instanceof UUID, results.toString());
        }
    }

    @Test
    void retryAfterAPriceChangeStillFindsTheOrder() {
        UUID customer = UUID.randomUUID();
        PlaceOrder request = new PlaceOrder(customer, "c1", Map.of("A", 1, "B", 2), null, 1_666);
        UUID order = orders.place(request, NOW);
        price("A", 1_200, NOW.plusSeconds(1));
        assertEquals(order, orders.place(request, NOW.plusSeconds(5)));
        assertReason(Reason.CHECKOUT_ID_REUSED, () -> orders.place(
                new PlaceOrder(customer, "c1", Map.of("A", 2), null, 2_400), NOW.plusSeconds(5)));
    }

    @Test
    void customerNeverPaysAPriceTheyDidNotSee() {
        price("A", 1_200, NOW.minusSeconds(1));
        assertReason(Reason.PRICE_CHANGED, () -> orders.place(basket(Map.of("A", 1), 1_000), NOW));
        assertReason(Reason.PRICE_CHANGED, () -> orders.place(basket(Map.of("A", 1), 1), NOW));
        orders.place(basket(Map.of("A", 1), 1_200), NOW);
    }

    @Test
    void paymentTurnsReservationIntoSale() {
        UUID order = orders.place(basket(Map.of("A", 2), 2_000), NOW);
        assertEquals(PaymentOutcome.CONFIRMED, orders.paymentConfirmed(order, "p1", 2_000));
        assertEquals(PaymentOutcome.ALREADY_CONFIRMED, orders.paymentConfirmed(order, "p1", 2_000));
        assertEquals(8, number("SELECT on_hand FROM stock WHERE sku = 'A'"));
        assertEquals(0, number("SELECT reserved FROM stock WHERE sku = 'A'"));
        assertTrue(orders.expireNext(LATER).isEmpty());
    }

    @Test
    void moneyThatCannotBeUsedIsRefunded() {
        UUID paid = orders.place(basket(Map.of("A", 1), 1_000), NOW);
        assertEquals(PaymentOutcome.REFUND_DUE, orders.paymentConfirmed(paid, "p0", 900));
        assertEquals(PaymentOutcome.CONFIRMED, orders.paymentConfirmed(paid, "p1", 1_000));
        assertEquals(PaymentOutcome.REFUND_DUE, orders.paymentConfirmed(paid, "p2", 1_000));

        UUID late = orders.place(basket(Map.of("A", 1), 1_000), NOW);
        assertEquals(late, orders.expireNext(LATER).orElseThrow());
        assertEquals(PaymentOutcome.REFUND_DUE, orders.paymentConfirmed(late, "p3", 1_000));
        assertEquals(PaymentOutcome.REFUND_DUE, orders.paymentConfirmed(late, "p3", 1_000));
        assertEquals(List.of("WRONG_AMOUNT 900", "PAID_TWICE 1000", "PAID_AFTER_CANCELLATION 1000"),
                jdbc.queryForList("SELECT reason || ' ' || amount_minor FROM refund ORDER BY source_id", String.class));
    }

    @Test
    void paymentRacingExpiryEndsInExactlyOneWay() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID order = orders.place(basket(Map.of("B", 1), 333), NOW);
            List<Object> results = race(8, i -> i % 2 == 0
                    ? orders.expireNext(LATER) : orders.paymentConfirmed(order, "pay-" + order, 333));
            assertTrue(results.stream().noneMatch(Exception.class::isInstance), results.toString());
            // Either the goods are sold, or the money goes back. Never both, never neither.
            String status = jdbc.queryForObject("SELECT status FROM shop_order WHERE id = ?", String.class, order);
            int refunds = jdbc.queryForObject("SELECT count(*) FROM refund WHERE order_id = ?", Integer.class, order);
            assertEquals(status.equals("CONFIRMED") ? 0 : 1, refunds, status);
        }
    }

    @Test
    void parallelExpiryFreesStockOnce() throws Exception {
        for (int i = 0; i < 30; i++) {
            orders.place(basket(Map.of("B", 3), 999), NOW);
        }
        List<Object> results = race(8, i -> {
            int expired = 0;
            while (orders.expireNext(LATER).isPresent()) {
                expired++;
            }
            return expired;
        });
        assertTrue(results.stream().allMatch(Integer.class::isInstance), results.toString());
        assertEquals(30, results.stream().mapToInt(Integer.class::cast).sum());
        assertEquals(0, number("SELECT reserved FROM stock WHERE sku = 'B'"));
    }

    @Test
    void couponLimitsHoldUnderLoad() throws Exception {
        coupon(100, 300, 5);
        List<Object> results = race(16, i -> orders.place(
                new PlaceOrder(UUID.randomUUID(), "c", Map.of("B", 1), "SAVE", 233), NOW));
        assertEquals(5, results.stream().filter(UUID.class::isInstance).count(), results.toString());
        assertEquals(11, refused(results, Reason.COUPON_NOT_APPLICABLE), results.toString());

        for (int i = 0; i < 5; i++) {
            assertTrue(orders.expireNext(LATER).isPresent());
        }
        UUID customer = UUID.randomUUID();
        orders.place(new PlaceOrder(customer, "c1", Map.of("B", 1), "SAVE", 233), NOW); // uses came back
        assertReason(Reason.COUPON_NOT_APPLICABLE, () -> orders.place(
                new PlaceOrder(customer, "c2", Map.of("B", 1), "SAVE", 233), NOW));
    }

    @Test
    void splittingNeverLosesAUnit() {
        assertArrayEquals(new long[] {33, 33, 34}, Allocation.split(100, new long[] {1_000, 1_000, 1_000}));
        Random random = new Random(7);
        for (int run = 0; run < 1_000; run++) {
            long[] weights = random.longs(1 + random.nextInt(8), 1, 10_000_000).toArray();
            long total = LongStream.of(weights).sum();
            long amount = random.nextLong(total + 1);
            long[] shares = Allocation.split(amount, weights);
            assertEquals(amount, LongStream.of(shares).sum());
            for (int i = 0; i < shares.length; i++) {
                assertTrue(shares[i] >= 0 && shares[i] <= weights[i]);
            }
        }
    }

    @Test
    void returningPieceByPieceGivesBackExactlyWhatWasPaid() {
        coupon(100, 0, 5);
        // 1,000 + 3 x 333 less 100: the three pieces were bought for 949, which 3 does not divide.
        UUID order = orders.place(
                new PlaceOrder(UUID.randomUUID(), "c", Map.of("A", 1, "B", 3), "SAVE", 1_899), NOW);
        orders.paymentConfirmed(order, "p1", 1_899);
        for (int i = 0; i < 3; i++) {
            returns.accept(order, "r" + i, "B", 1, i > 0);
        }
        returns.accept(order, "r9", "A", 1, true);
        assertEquals(1_899, number("SELECT sum(amount_minor) FROM refund"));
        assertEquals(999, number("SELECT on_hand FROM stock WHERE sku = 'B'")); // one was damaged
    }

    @Test
    void returnsAreLimitedToWhatWasBought() throws Exception {
        UUID order = orders.place(basket(Map.of("B", 3), 999), NOW);
        assertReason(Reason.NOT_RETURNABLE, () -> returns.accept(order, "early", "B", 1, true));
        orders.paymentConfirmed(order, "p1", 999);
        List<Object> results = race(12, i -> returns.accept(order, "r" + i, "B", 1, true));
        assertEquals(3, results.stream().filter(UUID.class::isInstance).count(), results.toString());
        assertEquals(9, refused(results, Reason.NOT_RETURNABLE), results.toString());

        UUID other = orders.place(basket(Map.of("B", 3), 999), NOW);
        orders.paymentConfirmed(other, "p2", 999);
        List<Object> repeats = race(12, i -> returns.accept(other, "same", "B", 2, true));
        assertEquals(1, repeats.stream().distinct().count(), repeats.toString());
        assertReason(Reason.REQUEST_ID_REUSED, () -> returns.accept(other, "same", "B", 1, true));
    }

    @Test
    void priorPriceIsTheLowestInForceDuringThePeriod() {
        product("C", 1_000, 1);
        price("C", 700, NOW.minus(Duration.ofDays(60)));
        price("C", 900, NOW.minus(Duration.ofDays(20)));
        price("C", 1_500, NOW.minus(Duration.ofDays(2)));
        price("C", 800, NOW);
        // 700 was set 60 days ago, but was still in force 30 days ago.
        assertEquals(700, prices.lowestBefore("C", NOW, Duration.ofDays(30)));
        // Raising the price two days before a sale does not make the discount look bigger.
        assertEquals(900, prices.lowestBefore("C", NOW, Duration.ofDays(10)));
        assertEquals(800, prices.priceAt("C", NOW));
        assertReason(Reason.UNKNOWN_SKU, () -> prices.lowestBefore("X", NOW, Duration.ofDays(30)));
        assertReason(Reason.UNKNOWN_SKU, () -> prices.priceAt("X", NOW));
    }

    @Test
    void historyCannotBeEdited() {
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE price_history SET price_minor = 1"));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM stock_movement"));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE stock SET reserved = on_hand + 1"));
    }

    private static PlaceOrder basket(Map<String, Integer> quantities, long total) {
        return new PlaceOrder(UUID.randomUUID(), UUID.randomUUID().toString(), quantities, null, total);
    }

    private static void product(String sku, long price, int quantity) {
        price(sku, price, Instant.parse("2020-01-01T00:00:00Z"));
        jdbc.update("INSERT INTO stock (sku, on_hand) VALUES (?, ?)", sku, quantity);
        jdbc.update("INSERT INTO stock_movement (sku, type, source_id, quantity) VALUES (?, 'RECEIPT', 'opening', ?)",
                sku, quantity);
    }

    private static void price(String sku, long price, Instant from) {
        jdbc.update("INSERT INTO price_history VALUES (?, ?, ?)", sku, price, PriceBook.utc(from));
    }

    private static void coupon(long discount, long minimum, int maxUses) {
        jdbc.update("INSERT INTO coupon (code, discount_minor, minimum_minor, max_uses) VALUES ('SAVE', ?, ?, ?)",
                discount, minimum, maxUses);
    }

    private static long number(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static long refused(List<Object> results, Reason reason) {
        return results.stream().filter(r -> r instanceof ShopException e && e.reason() == reason).count();
    }

    private static void assertReason(Reason expected, Executable action) {
        assertEquals(expected, assertThrows(ShopException.class, action).reason());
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
