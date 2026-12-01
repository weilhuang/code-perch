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
