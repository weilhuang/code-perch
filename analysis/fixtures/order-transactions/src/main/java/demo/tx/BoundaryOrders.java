package demo.tx;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import jdk.jfr.Recording;
import org.apache.ibatis.executor.BatchExecutor;
import org.apache.ibatis.session.ExecutorType;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.*;

/** 在新建的三个订单行上观察实际 flush、Spring 完成及 JDBC 自动提交。 */
public final class BoundaryOrders {
    public record Result(
            List<Integer> flushedRows,
            int autoRows,
            String batchState,
            String autoState,
            String otherState) {}

    private record Attempt(String tx, String scope, String boundary) {
        Attempt(String boundary) {
            this(UUID.randomUUID().toString(), UUID.randomUUID().toString(), boundary);
        }

        void record(String phase, int rows, String state, int slot) {
            var event = new OrderTransactions.TransactionFact();
            event.protocol = 3;
            event.transactionId = tx;
            event.scopeId = scope;
            event.boundary = boundary;
            event.phase = phase;
            event.rows = rows;
            event.state = state;
            event.batchSlot = slot;
            event.commit();
        }
    }

    private static List<Integer> batch(Path file, Connection connection) throws Exception {
        var source = new SingleConnectionDataSource(connection, true);
        var sessions = OrderTransactions.sessions(source, ExecutorType.BATCH);
        var mapper = sessions.getMapper(OrderTransactions.Orders.class);
        var tx = new Attempt("SPRING_BATCH");
        var flushed = new ArrayList<Integer>();
        new TransactionTemplate(new DataSourceTransactionManager(source))
                .executeWithoutResult(
                        status -> {
                            var bound = DataSourceUtils.getConnection(source);
                            try {
                                if (!TransactionSynchronizationManager.isActualTransactionActive()
                                        || DataSourceUtils.getTargetConnection(bound) != connection
                                        || bound.getAutoCommit())
                                    throw new IllegalStateException(
                                            "UNEXPECTED_FIXTURE_TRANSACTION");
                                TransactionSynchronizationManager.registerSynchronization(
                                        new TransactionSynchronization() {
                                            @Override
                                            public void afterCompletion(int code) {
                                                String phase =
                                                        switch (code) {
                                                            case STATUS_COMMITTED -> "COMMITTED";
                                                            case STATUS_ROLLED_BACK ->
                                                                    "ROLLED_BACK";
                                                            default -> "COMPLETION_UNKNOWN";
                                                        };
                                                tx.record(phase, -1, "", 0);
                                            }
                                        });
                                for (int slot = 1; slot <= 2; slot++) {
                                    int pending = mapper.pay("training", 1001);
                                    if (pending != BatchExecutor.BATCH_UPDATE_RETURN_VALUE)
                                        throw new IllegalStateException("UNEXPECTED_QUEUE_RESULT");
                                    tx.record("BATCH_QUEUED", -1, "", slot);
                                }
                                // 直接在已绑定连接读取。通过 Mapper 查询会先触发 flush。
                                tx.record(
                                        "APPLICATION_BEFORE_FLUSH",
                                        -1,
                                        OrderTransactions.state(bound, "training", 1001),
                                        0);
                                var batches = sessions.flushStatements();
                                if (batches.size() != 1
                                        || batches.getFirst().getUpdateCounts().length != 2)
                                    throw new IllegalStateException("UNEXPECTED_BATCH_SHAPE");
                                for (int rows : batches.getFirst().getUpdateCounts()) {
                                    flushed.add(rows);
                                    tx.record("BATCH_RESULT", rows, "", flushed.size());
                                }
                                tx.record(
                                        "APPLICATION_READ",
                                        -1,
                                        OrderTransactions.state(bound, "training", 1001),
                                        0);
                                tx.record(
                                        "INDEPENDENT_BEFORE",
                                        -1,
                                        OrderTransactions.independent(file, "training", 1001),
                                        0);
                            } catch (SQLException failure) {
                                throw new IllegalStateException("FIXTURE_BATCH_FAILED", failure);
                            } finally {
                                DataSourceUtils.releaseConnection(bound, source);
                            }
                        });
        tx.record(
                "INDEPENDENT_AFTER", -1, OrderTransactions.independent(file, "training", 1001), 0);
        return List.copyOf(flushed);
    }

    private static int autoCommit(Path file, String url, boolean recordMode) throws SQLException {
        var tx = new Attempt("JDBC_AUTOCOMMIT");
        try (var writer = DriverManager.getConnection(url)) {
            tx.record(
                    "INDEPENDENT_BEFORE",
                    -1,
                    OrderTransactions.independent(file, "training", 1002),
                    0);
            if (!writer.getAutoCommit()) throw new IllegalStateException("AUTOCOMMIT_DISABLED");
            if (recordMode) tx.record("JDBC_AUTO_ON", -1, "", 0);
            int rows;
            try (var command =
                    writer.prepareStatement(
                            "UPDATE orders SET state='PAID' WHERE tenant='training' AND id=1002 AND state='PENDING'")) {
                rows = command.executeUpdate();
            }
            tx.record("JDBC_DML_RETURN", rows, "", 0);
            tx.record(
                    "INDEPENDENT_AFTER",
                    -1,
                    OrderTransactions.independent(file, "training", 1002),
                    0);
            return rows;
        }
    }

    public static Result run(Path newDirectory, boolean recordMode) throws Exception {
        var root = Files.createDirectory(newDirectory).toRealPath();
        var file = Files.createFile(root.resolve("orders.sqlite"));
        var url = "jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=rw";
        try (var writer = DriverManager.getConnection(url);
                var setup = writer.createStatement();
                var recording = new Recording()) {
            OrderTransactions.initialize(setup);
            recording.enable(OrderTransactions.TransactionFact.class).withoutStackTrace();
            recording.start();
            var counts = batch(file, writer);
            int rows = autoCommit(file, url, recordMode);
            recording.stop();
            recording.dump(root.resolve("transactions.jfr"));
            return new Result(
                    counts,
                    rows,
                    OrderTransactions.independent(file, "training", 1001),
                    OrderTransactions.independent(file, "training", 1002),
                    OrderTransactions.independent(file, "other", 1001));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 && !(args.length == 2 && args[1].equals("--omit-auto-mode")))
            throw new IllegalArgumentException(
                    "Expected a new fixture directory and optional --omit-auto-mode");
        System.out.println(run(Path.of(args[0]), args.length == 1));
    }
}
