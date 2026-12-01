package demo.tx;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import jdk.jfr.Recording;
import org.apache.ibatis.datasource.pooled.PooledDataSource;

/** 两个 Spring 事务在同一业务键的更新前汇合；第三个事务借用池中已归还的连接。 */
public final class PooledOrders {
    public record Attempt(String transactionId, String scope, OrderTransactions.Borrow borrow) {}

    public record Result(
            List<Attempt> attempts,
            String heldBefore,
            String heldAfter,
            String freshAfter,
            String otherAfter) {}

    private final PooledDataSource pool;
    private final Path database;
    private final Map<Connection, String> physical = new IdentityHashMap<>();

    private PooledOrders(Path database) {
        this.database = database;
        pool =
                new PooledDataSource(
                        "org.sqlite.JDBC",
                        "jdbc:sqlite:"
                                + database.toUri().toASCIIString()
                                + "?mode=rw&busy_timeout=5000",
                        null,
                        null);
        pool.setPoolMaximumActiveConnections(2);
        pool.setPoolMaximumIdleConnections(2);
    }

    private Attempt borrow(String tenant, String scope, boolean rollback, Runnable ready)
            throws Exception {
        try (var loan = pool.getConnection()) {
            var actual = PooledDataSource.unwrapConnection(loan);
            if (actual == loan)
                throw new IllegalStateException("POOL_DID_NOT_REPORT_PHYSICAL_CONNECTION");
            String id;
            synchronized (physical) {
                id = physical.computeIfAbsent(actual, unused -> UUID.randomUUID().toString());
            }
            var borrow = new OrderTransactions.Borrow(id, UUID.randomUUID().toString());
            var fixture = new OrderTransactions(database, loan, borrow, ready);
            return new Attempt(fixture.attempt(tenant, 1001, scope, rollback, true), scope, borrow);
        }
    }

    private static void meet(CyclicBarrier active) {
        try {
            active.await(12, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("INTERRUPTED_FIXTURE", stopped);
        } catch (BrokenBarrierException | TimeoutException failed) {
            throw new IllegalStateException("TRANSACTIONS_DID_NOT_OVERLAP", failed);
        }
    }

    public static Result run(Path freshDirectory) throws Exception {
        var dir = Files.createDirectory(freshDirectory).toRealPath();
        var file = Files.createFile(dir.resolve("orders.sqlite"));
        String url = "jdbc:sqlite:" + file.toUri().toASCIIString();
        try (var setup = DriverManager.getConnection(url + "?mode=rw");
                var stmt = setup.createStatement()) {
            try (var mode = stmt.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!mode.next() || !"wal".equals(mode.getString(1)))
                    throw new IllegalStateException("WAL_REQUIRED");
            }
            OrderTransactions.initialize(stmt);
        }
        var test = new PooledOrders(file);
        try (var observation = DriverManager.getConnection(url + "?mode=ro");
                var recording = new Recording();
                var workers = Executors.newFixedThreadPool(2)) {
            observation.setAutoCommit(false);
            var before = OrderTransactions.state(observation, "training", 1001);
            recording.enable(OrderTransactions.TransactionFact.class).withoutStackTrace();
            recording.start();
            var active = new CyclicBarrier(2);
            String scope = UUID.randomUUID().toString();
            Callable<Attempt> update =
                    () -> test.borrow("training", scope, false, () -> meet(active));
            var first = workers.submit(update);
            var second = workers.submit(update);
            var a = first.get(25, TimeUnit.SECONDS);
            var b = second.get(25, TimeUnit.SECONDS);
            var c = test.borrow("other", UUID.randomUUID().toString(), true, () -> {});
            var held = OrderTransactions.state(observation, "training", 1001);
            observation.rollback();
            var fresh = OrderTransactions.state(observation, "training", 1001);
            var other = OrderTransactions.state(observation, "other", 1001);
            recording.stop();
            recording.dump(dir.resolve("transactions.jfr"));
            return new Result(List.of(a, b, c), before, held, fresh, other);
        } finally {
            test.pool.forceCloseAll();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1)
            throw new IllegalArgumentException("Expected a new fixture directory");
        var result = run(Path.of(args[0]));
        System.out.println(
                "heldBefore="
                        + result.heldBefore()
                        + " heldAfter="
                        + result.heldAfter()
                        + " freshAfter="
                        + result.freshAfter()
                        + " otherAfter="
                        + result.otherAfter());
    }
}
