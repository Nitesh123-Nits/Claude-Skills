package com.example.parcels;

import static com.example.parcels.ScanType.ARRIVED_AT_HUB;
import static com.example.parcels.ScanType.ATTEMPT_FAILED;
import static com.example.parcels.ScanType.DECLARED_LOST;
import static com.example.parcels.ScanType.DELIVERED;
import static com.example.parcels.ScanType.OUT_FOR_DELIVERY;
import static com.example.parcels.ScanType.PICKED_UP;
import static com.example.parcels.ScanType.RETURNED;
import static com.example.parcels.ScanType.RETURN_STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.parcels.ParcelService.Outcome;
import com.example.parcels.ParcelService.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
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
class ParcelTemplateTest {

    private static final Instant NINE = Instant.parse("2027-01-05T09:00:00Z");
    private static final String HUB = "HUB:BOM1";

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static ParcelService parcels;
    private static DispatchService dispatch;
    private static CashService cash;
    private static PositionService positions;

    private UUID courier;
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
        @Bean ParcelService parcelService(JdbcClient jdbc) { return new ParcelService(jdbc); }
        @Bean DispatchService dispatchService(JdbcClient jdbc) { return new DispatchService(jdbc, Duration.ofMinutes(2)); }
        @Bean CashService cashService(JdbcClient jdbc) { return new CashService(jdbc); }
        @Bean PositionService positionService(JdbcClient jdbc) { return new PositionService(jdbc); }
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        parcels = context.getBean(ParcelService.class);
        dispatch = context.getBean(DispatchService.class);
        cash = context.getBean(CashService.class);
        positions = context.getBean(PositionService.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void freshSchema() throws Exception {
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        jdbc.execute(Files.readString(Path.of(System.getProperty("template.dir"), "schema.sql")));
        courier = courier(5, 10_000);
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
        assertEquals(6, checks);
    }

    @Test
    void parcelTravelsFromSenderToRecipient() {
        UUID parcel = parcel(0);
        assertResult(Outcome.APPLIED, ParcelStatus.IN_TRANSIT, scan(parcel, PICKED_UP, 0));
        assertResult(Outcome.APPLIED, ParcelStatus.AT_HUB, scan(parcel, ARRIVED_AT_HUB, 60));
        assertEquals(HUB, holder(parcel));
        assertResult(Outcome.APPLIED, ParcelStatus.OUT_FOR_DELIVERY, scan(parcel, OUT_FOR_DELIVERY, 120));
        assertResult(Outcome.APPLIED, ParcelStatus.DELIVERED, scan(parcel, DELIVERED, 180));
        assertEquals("RECIPIENT", holder(parcel));
        assertTrue(scan(parcel, ARRIVED_AT_HUB, 240).needsReview(), "a delivered parcel must not reappear");
        assertEquals("RECIPIENT", holder(parcel));
    }

    @Test
    void sameScanUploadedManyTimesCountsOnce() throws Exception {
        UUID parcel = outForDelivery(500);
        Scan delivered = new Scan(parcel, "app", "d1", DELIVERED, at(180), null, null, "photo-1", 500);
        List<Object> results = race(16, i -> parcels.record(delivered, at(181)).outcome());
        assertEquals(1, results.stream().filter(Outcome.APPLIED::equals).count(), results.toString());
        assertEquals(15, results.stream().filter(Outcome.DUPLICATE::equals).count(), results.toString());
        assertEquals(1, number("SELECT count(*) FROM cod_collection"));
    }

    @Test
    void lateScansAreKeptButDoNotMoveTheParcelBack() {
        UUID parcel = parcel(0);
        scan(parcel, OUT_FOR_DELIVERY, 120);
        assertResult(Outcome.LATE, ParcelStatus.OUT_FOR_DELIVERY, scan(parcel, ARRIVED_AT_HUB, 60));
        assertEquals(courierHolder(), holder(parcel));
        assertEquals(2, number("SELECT count(*) FROM parcel_event"));
    }

    @Test
    void lateFailedAttemptStillCounts() {
        UUID parcel = parcel(0);
        scan(parcel, OUT_FOR_DELIVERY, 0);
        scan(parcel, ARRIVED_AT_HUB, 300);
        // The courier was offline at the door, and the app uploads in the evening.
        assertResult(Outcome.LATE, ParcelStatus.AT_HUB, scan(parcel, ATTEMPT_FAILED, 100));
        assertEquals(1, number("SELECT attempts FROM parcel"));
    }

    @Test
    void lateDeliveryIsRaisedNotFiled() {
        UUID parcel = parcel(0);
        scan(parcel, OUT_FOR_DELIVERY, 0);
        scan(parcel, DECLARED_LOST, 600);
        Result result = scan(parcel, DELIVERED, 100);
        assertResult(Outcome.CONFLICT, ParcelStatus.LOST, result);
        assertTrue(result.needsReview());
    }

    @Test
    void deviceClockAheadDoesNotBlockLaterScans() {
        UUID parcel = parcel(0);
        parcels.record(new Scan(parcel, "app", "fast", PICKED_UP, at(60 * 24 * 365), courierHolder(), null, null, 0), at(0));
        assertResult(Outcome.APPLIED, ParcelStatus.AT_HUB, scan(parcel, ARRIVED_AT_HUB, 60));
    }

    @Test
    void custodyGapIsAppliedAndFlagged() {
        UUID parcel = parcel(0);
        scan(parcel, ARRIVED_AT_HUB, 0);
        // Courier says they got it from another hub: it is with them, but someone skipped a scan.
        Result result = parcels.record(new Scan(parcel, "app", "g1", OUT_FOR_DELIVERY, at(60), courierHolder(),
                "HUB:DEL2", null, 0), at(60));
        assertResult(Outcome.APPLIED, ParcelStatus.OUT_FOR_DELIVERY, result);
        assertTrue(result.needsReview());
        assertEquals(courierHolder(), holder(parcel));
    }

    @Test
    void returnGoesBackToTheSender() {
        UUID parcel = parcel(700);
        scan(parcel, OUT_FOR_DELIVERY, 0);
        scan(parcel, ATTEMPT_FAILED, 60);
        assertResult(Outcome.APPLIED, ParcelStatus.RETURNING, scan(parcel, RETURN_STARTED, 120));
        assertResult(Outcome.APPLIED, ParcelStatus.RETURNING, scan(parcel, ARRIVED_AT_HUB, 180));
        assertResult(Outcome.CONFLICT, ParcelStatus.RETURNING, scan(parcel, OUT_FOR_DELIVERY, 200));
        assertResult(Outcome.APPLIED, ParcelStatus.RETURNED, scan(parcel, RETURNED, 240));
        assertEquals("SENDER", holder(parcel));
        assertEquals(0, number("SELECT count(*) FROM cod_collection"));
    }

    @Test
    void deliveryNeedsProofAndACourier() {
        UUID parcel = parcel(0);
        assertThrows(IllegalArgumentException.class,
                () -> new Scan(parcel, "app", "x", DELIVERED, at(0), null, null, " ", 0));
        scan(parcel, ARRIVED_AT_HUB, 0);
        assertResult(Outcome.CONFLICT, ParcelStatus.AT_HUB, scan(parcel, DELIVERED, 60));
    }

    @Test
    void oneParcelIsOfferedToOneCourier() throws Exception {
        UUID parcel = parcel(0);
        List<UUID> couriers = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            couriers.add(courier(5, 0));
        }
        List<Object> results = race(16, i -> dispatch.offer(parcel, couriers.get(i), NINE));
        assertEquals(1, results.stream().filter(r -> r instanceof Optional<?> o && o.isPresent()).count(), results.toString());
        assertEquals(15, results.stream().filter(Optional.empty()::equals).count(), results.toString());
    }

    @Test
    void courierIsNeverOverloaded() throws Exception {
        List<UUID> waiting = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            waiting.add(parcel(0));
        }
        List<Object> results = race(16, i -> dispatch.offer(waiting.get(i), courier, NINE));
        assertEquals(5, results.stream().filter(r -> r instanceof Optional<?> o && o.isPresent()).count(), results.toString());
    }

    @Test
    void deliveryRacingAnOfferLeavesNoOpenJob() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID parcel = outForDelivery(10);
            Scan delivered = new Scan(parcel, "app", "d" + round, DELIVERED, at(180), null, null, "photo", 10);
            List<Object> results = race(8, i -> i % 2 == 0
                    ? parcels.record(delivered, at(181)) : dispatch.offer(parcel, courier, NINE));
            assertTrue(results.stream().noneMatch(Exception.class::isInstance), results.toString());
        }
        assertEquals(0, number("SELECT count(*) FROM assignment WHERE status IN ('OFFERED', 'ACCEPTED')"));
    }

    @Test
    void cashLimitCountsCashInHandAndCashToCome() {
        UUID first = parcel(6_000);
        dispatch.offer(first, courier, NINE).orElseThrow();
        assertTrue(dispatch.offer(parcel(4_001), courier, NINE).isEmpty());
        dispatch.offer(parcel(4_000), courier, NINE).orElseThrow();
        scan(first, OUT_FOR_DELIVERY, 0);
        scan(first, DELIVERED, 60, 6_000);
        assertTrue(dispatch.offer(parcel(1), courier, NINE).isEmpty(), "still carrying the cash");
        cash.deposit(courier, "desk-1", 6_000);
        assertTrue(dispatch.offer(parcel(1), courier, NINE).isPresent());
    }

    @Test
    void offerIsAcceptedOrExpiresNeverBoth() throws Exception {
        UUID parcel = parcel(0);
        UUID offer = dispatch.offer(parcel, courier, NINE).orElseThrow();
        assertFalse(dispatch.accept(offer, courier(5, 0), NINE), "someone else's offer");
        assertTrue(dispatch.accept(offer, courier, NINE.plusSeconds(60)));
        assertTrue(dispatch.accept(offer, courier, NINE.plusSeconds(600)), "a repeated tap");
        assertEquals(0, dispatch.expireOffers(NINE.plusSeconds(600)));

        UUID ignored = dispatch.offer(parcel(0), courier, NINE).orElseThrow();
        assertFalse(dispatch.accept(ignored, courier, NINE.plusSeconds(120)));
        assertEquals(1, dispatch.expireOffers(NINE.plusSeconds(120)));
        UUID refusedParcel = parcel(0);
        UUID refused = dispatch.offer(refusedParcel, courier, NINE).orElseThrow();
        assertTrue(dispatch.reject(refused, courier));
        assertTrue(dispatch.offer(refusedParcel, courier(5, 0), NINE).isPresent());
    }

    @Test
    void depositClosesEveryDebtOnceAndShowsTheDifference() throws Exception {
        for (int i = 0; i < 3; i++) {
            UUID parcel = parcel(1_000);
            scan(parcel, OUT_FOR_DELIVERY, 0);
            // The last customer paid 100 too little.
            assertEquals(i == 2, scan(parcel, DELIVERED, 60, i == 2 ? 900 : 1_000).needsReview());
        }
        List<Object> results = race(8, i -> cash.deposit(courier, "desk-1", 2_900));
        assertEquals(1, results.stream().distinct().count(), results.toString());
        assertEquals(-100, ((CashService.Deposit) results.get(0)).differenceMinor());
        assertThrows(IllegalStateException.class, () -> cash.deposit(courier, "desk-2", 1));
        assertThrows(IllegalStateException.class, () -> cash.deposit(courier, "desk-1", 3_000));
    }

    @Test
    void positionNeverJumpsBack() throws Exception {
        List<Integer> minutes = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16));
        Collections.shuffle(minutes);
        race(16, i -> positions.report(courier, minutes.get(i), 72.8, at(minutes.get(i))));
        assertEquals(16, number("SELECT latitude FROM courier_position"));
        assertFalse(positions.report(courier, 1, 72.8, at(1)));
    }

    @Test
    void repeatedBookingIsOneParcel() throws Exception {
        List<Object> results = race(16, i -> parcels.create("shop", "order-1", 100));
        assertEquals(1, results.stream().distinct().count(), results.toString());
        assertThrows(IllegalStateException.class, () -> parcels.create("shop", "order-1", 200));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM parcel_event"));
    }

    private UUID parcel(long cod) {
        return parcels.create("shop", UUID.randomUUID().toString(), cod);
    }

    private UUID outForDelivery(long cod) {
        UUID parcel = parcel(cod);
        scan(parcel, OUT_FOR_DELIVERY, 120);
        return parcel;
    }

    private Result scan(UUID parcel, ScanType type, int minute) {
        return scan(parcel, type, minute, 0);
    }

    private Result scan(UUID parcel, ScanType type, int minute, long collected) {
        String holder = !type.isHandover() ? null : type == ARRIVED_AT_HUB ? HUB : courierHolder();
        String proof = type == DELIVERED ? "photo" : null;
        // Received at the end of the day, whatever the order in which things happened.
        return parcels.record(new Scan(parcel, "test", "e" + eventNumber++, type, at(minute), holder, null, proof, collected),
                at(60 * 12));
    }

    private String courierHolder() {
        return "COURIER:" + courier;
    }

    private static UUID courier(int maxParcels, long cashLimit) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO courier (id, max_parcels, cash_limit_minor) VALUES (?, ?, ?)", id, maxParcels, cashLimit);
        return id;
    }

    private static String holder(UUID parcel) {
        return jdbc.queryForObject("SELECT holder FROM parcel WHERE id = ?", String.class, parcel);
    }

    private static Instant at(int minute) {
        return NINE.plus(Duration.ofMinutes(minute));
    }

    private static long number(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static void assertResult(Outcome outcome, ParcelStatus status, Result actual) {
        assertEquals(outcome + " " + status, actual.outcome() + " " + actual.status());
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
