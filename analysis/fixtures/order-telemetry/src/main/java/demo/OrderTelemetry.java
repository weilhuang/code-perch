package demo;

import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Scope;
import io.opentelemetry.exporter.logging.otlp.OtlpJsonLoggingSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jdk.jfr.*;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.logging.*;

/** SQLite 夹具使用独立写连接和只读观察连接。OTLP 来源于 Java SDK 的正式导出器。 */
public final class OrderTelemetry {
    @Name("demo.CodePerchOrderStep") @Label("Fixture order step")
    static class StepEvent extends Event { String operation; String traceId; String spanId; }

    @FunctionalInterface private interface Work<T> { T run(Span span) throws SQLException; }
    public record Outcome(String attempt, int affected, String appBeforeEnd, String otherBeforeEnd,
                          String otherAfterEnd, int receipts) {}

    private final Tracer tracer;
    private final Connection app, observer;
    private final boolean includeCounts;
    private int receipts;
    private int startedSteps;
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private OrderTelemetry(Tracer tracer, Connection app, Connection observer, boolean counts) {
        this.tracer = tracer; this.app = app; this.observer = observer; this.includeCounts = counts;
    }

    private <T> T step(String operation, Work<T> work) throws SQLException {
        var span = tracer.spanBuilder(operation).startSpan();
        int sequence = ++startedSteps;
        span.setAttribute("app.order.operation", operation);
        var site = WALKER.walk(frames -> frames.skip(1).findFirst()).orElse(null);
        if (site != null && site.getDeclaringClass() == OrderTelemetry.class
                && "OrderTelemetry.java".equals(site.getFileName()) && site.getLineNumber() > 0) {
            span.setAttribute("app.fixture.source_sha256", FixtureBuild.SOURCE_SHA256);
            span.setAttribute("app.fixture.call_line", (long) site.getLineNumber());
        }
        span.setAttribute("fixture.private", "PRIVATE_OTLP_SENTINEL");
        var event = new StepEvent();
        event.operation = operation;
        event.traceId = span.getSpanContext().getTraceId();
        event.spanId = span.getSpanContext().getSpanId();
        event.begin();
        try (Scope ignored = span.makeCurrent()) {
            return work.run(span);
        } catch (SQLException failed) {
            span.setStatus(StatusCode.ERROR);
            throw failed;
        } finally {
            // 同一夹具实例串行执行；只声明本次实际启动的子 span 数量。
            if ("applyPayment".equals(operation)) span.setAttribute("app.order.descendant_spans", (long) (startedSteps - sequence));
            event.commit();
            span.end();
        }
    }

    private static final class BeforeCommit extends SQLException {
        final int rows;
        final String appState, otherState;
        BeforeCommit(int rows, String appState, String otherState) {
            super("Fixture failure before commit");
            this.rows = rows;
            this.appState = appState;
            this.otherState = otherState;
        }
    }

    private Outcome attempt(String label, int order, boolean fail) throws SQLException {
        try {
            return payment(label, order, fail);
        } catch (BeforeCommit expected) {
            // 根 span 已因真实异常退出；观察者在回滚后重新读取。
            return new Outcome(label, expected.rows, expected.appState, expected.otherState,
                    state(observer, order), receipts);
        }
    }

    private Outcome payment(String label, int order, boolean fail) throws SQLException {
        return step("applyPayment", root -> {
            int affected = step("markPaid", update -> {
                try (var stmt = app.prepareStatement("UPDATE orders SET state='PAID' WHERE tenant=? AND id=? AND state='PENDING'")) {
                    stmt.setString(1, "training"); stmt.setInt(2, order);
                    int rows = stmt.executeUpdate();
                    if (includeCounts) update.setAttribute("app.order.rows_affected", (long) rows);
                    return rows;
                }
            });
            String local = state(app, order), other = state(observer, order);
            try {
                if (fail) throw new BeforeCommit(affected, local, other);
                step("commit", s -> { app.commit(); return null; });
                if (ReceiptPolicy.shouldRecord(affected)) step("recordReceipt", s -> ++receipts);
            } catch (SQLException failure) {
                step("rollback", s -> { app.rollback(); return null; });
                throw failure;
            }
            return new Outcome(label, affected, local, other, state(observer, order), receipts);
        });
    }

    private static String state(Connection connection, int id) throws SQLException {
        try (var stmt = connection.prepareStatement("SELECT state FROM orders WHERE tenant='training' AND id=?")) {
            stmt.setInt(1, id);
            try (var row = stmt.executeQuery()) { if (!row.next()) throw new SQLException("Missing fixture row"); return row.getString(1); }
        }
    }

    static Connection observer(Path database) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + database.toUri().toASCIIString() + "?mode=ro");
    }

    public static List<Outcome> generate(Path output, boolean counts) throws Exception {
        Files.createDirectories(output);
        for (String file : List.of("A.json", "B.json", "C.json", "orders.jfr"))
            if (Files.exists(output.resolve(file))) throw new FileAlreadyExistsException(file);
        Path database = Files.createFile(output.resolve("orders.sqlite"));
        String url = "jdbc:sqlite:" + database.toUri().toASCIIString() + "?mode=rw";
        var batches = new ArrayList<String>();
        var logger = Logger.getLogger(OtlpJsonLoggingSpanExporter.class.getName());
        var collector = new Handler() {
            @Override public void publish(LogRecord r) { batches.add(r.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        synchronized (OrderTelemetry.class) {
            boolean previous = logger.getUseParentHandlers();
            logger.setUseParentHandlers(false); logger.addHandler(collector);
            try (var provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(OtlpJsonLoggingSpanExporter.create())).build();
                 var recording = new Recording(); var app = DriverManager.getConnection(url); var observer = observer(database)) {
                recording.enable(StepEvent.class).withoutStackTrace();
                recording.start();
                try (var setup = app.createStatement()) {
                    setup.execute("PRAGMA application_id=1129333576");
                    setup.execute("CREATE TABLE orders(tenant TEXT NOT NULL,id INTEGER NOT NULL,state TEXT NOT NULL,PRIMARY KEY(tenant,id))");
                    setup.execute("INSERT INTO orders VALUES('training',1001,'PENDING'),('training',1002,'PENDING'),('other',1001,'PENDING')");
                }
                app.setAutoCommit(false);
                var fixture = new OrderTelemetry(provider.get("codeperch-fixture"), app, observer, counts);
                var results = new ArrayList<Outcome>();
                for (String label : List.of("A", "B", "C")) {
                    batches.clear();
                    results.add(fixture.attempt(label, label.equals("C") ? 1002 : 1001, label.equals("C")));
                    if (batches.isEmpty()) throw new IllegalStateException("No OTLP resource spans exported");
                    Files.writeString(output.resolve(label + ".json"), "{\"resourceSpans\":[" + String.join(",", batches) + "]}",
                            StandardOpenOption.CREATE_NEW);
                }
                recording.stop();
                recording.dump(output.resolve("orders.jfr"));
                try (var check = observer.createStatement(); var rows = check.executeQuery("SELECT state FROM orders WHERE tenant='other' AND id=1001")) {
                    if (!rows.next() || !"PENDING".equals(rows.getString(1))) throw new IllegalStateException("Fixture tenant crossed");
                }
                return List.copyOf(results);
            } finally { logger.removeHandler(collector); logger.setUseParentHandlers(previous); }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 && !(args.length == 2 && args[1].equals("--omit-row-counts"))) throw new IllegalArgumentException("Output directory required");
        Path output = Path.of(args[0]);
        long began = System.currentTimeMillis();
        for (var result : generate(output, args.length == 1)) System.out.println(result);
        long ended = System.currentTimeMillis();
        var process = ProcessHandle.current();
        var start = process.info().startInstant();
        if (start.isEmpty()) return;
        String build;
        try (var input = OrderTelemetry.class.getResourceAsStream("OrderTelemetry.class")) { build = digest(input); }
        for (String name : List.of("A.json", "B.json", "C.json", "orders.jfr")) {
            try (var input = Files.newInputStream(output.resolve(name))) {
                String format = name.endsWith(".jfr") ? "JFR" : "OTLP_JSON";
                System.out.printf(Locale.ROOT, "CODEPERCH_FILE_V1 %d %d %d %d %s %s %s%n",
                        process.pid(), start.get().toEpochMilli(), began, ended, format, build, digest(input));
            }
        }
    }
    private static String digest(java.io.InputStream input) throws Exception {
        var hash = java.security.MessageDigest.getInstance("SHA-256");
        try (var stream = new java.security.DigestInputStream(input, hash)) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
}
