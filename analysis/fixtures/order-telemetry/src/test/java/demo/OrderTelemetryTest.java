package demo;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.List;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OrderTelemetryTest {
    @Test
    void independentTransactionsAndRecordedStepsAgree(@TempDir Path dir) throws Exception {
        var results = OrderTelemetry.generate(dir, true);
        assertEquals(
                List.of(
                        new OrderTelemetry.Outcome("A", 1, "PAID", "PENDING", "PAID", 1),
                        new OrderTelemetry.Outcome("B", 0, "PAID", "PAID", "PAID", 1),
                        new OrderTelemetry.Outcome("C", 1, "PAID", "PENDING", "PENDING", 1)),
                results);
        var database = dir.resolve("orders.sqlite");
        assertTrue(Files.isRegularFile(database));
        try (var observer = OrderTelemetry.observer(database);
                var query = observer.createStatement()) {
            var denied =
                    assertThrows(
                            java.sql.SQLException.class,
                            () ->
                                    query.executeUpdate(
                                            "UPDATE orders SET state='CHANGED' WHERE tenant='training' AND id=1001"));
            assertEquals(8, denied.getErrorCode() & 255); // SQLite 主错误码 READONLY。
            try (var rows =
                    query.executeQuery("SELECT tenant,id,state FROM orders ORDER BY tenant,id")) {
                var actual = new java.util.ArrayList<String>();
                while (rows.next())
                    actual.add(rows.getString(1) + "/" + rows.getInt(2) + "/" + rows.getString(3));
                assertEquals(
                        List.of(
                                "other/1001/PENDING",
                                "training/1001/PAID",
                                "training/1002/PENDING"),
                        actual);
            }
        }
        var steps =
                RecordingFile.readAllEvents(dir.resolve("orders.jfr")).stream()
                        .filter(e -> e.getEventType().getName().equals("demo.CodePerchOrderStep"))
                        .toList();
        assertEquals(10, steps.size());
        assertEquals(3, steps.stream().map(e -> e.getString("traceId")).distinct().count());
        assertTrue(Files.readString(dir.resolve("A.json")).contains("recordReceipt"));
        assertFalse(Files.readString(dir.resolve("B.json")).contains("recordReceipt"));
        assertTrue(Files.readString(dir.resolve("C.json")).contains("rollback"));
    }
}
