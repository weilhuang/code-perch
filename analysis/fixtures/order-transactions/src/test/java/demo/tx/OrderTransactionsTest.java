package demo.tx;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OrderTransactionsTest {
    @Test
    void mapperAndIndependentReadsMatchSpringCompletion(@TempDir Path root) throws Exception {
        var dir = root.resolve("fixture");
        var result = OrderTransactions.run(dir, true);
        assertEquals(Connection.TRANSACTION_SERIALIZABLE, result.isolation());
        assertEquals("PENDING", result.otherTenantState());
        assertEquals(List.of("COMMITTED", "COMMITTED", "ROLLED_BACK"), result.completions());
        var facts = result.facts();
        assertEquals(
                List.of(1, 0, 1),
                facts.stream()
                        .filter(e -> e.phase().equals("MAPPER_UPDATE"))
                        .map(OrderTransactions.Fact::rows)
                        .toList());
        assertEquals(List.of("PAID", "PAID", "PAID"), states(facts, "APPLICATION_READ"));
        assertEquals(List.of("PENDING", "PAID", "PENDING"), states(facts, "INDEPENDENT_BEFORE"));
        assertEquals(List.of("PAID", "PAID", "PENDING"), states(facts, "INDEPENDENT_AFTER"));
        assertEquals(
                3, facts.stream().map(OrderTransactions.Fact::transactionId).distinct().count());
        assertEquals(2, facts.stream().map(OrderTransactions.Fact::scopeId).distinct().count());
        var events =
                RecordingFile.readAllEvents(dir.resolve("transactions.jfr")).stream()
                        .filter(
                                e ->
                                        e.getEventType()
                                                .getName()
                                                .equals("demo.CodePerchFixtureTransaction"))
                        .toList();
        assertEquals(facts.size(), events.size());
        for (int i = 0; i < facts.size(); i++) {
            var f = facts.get(i);
            var e = events.get(i);
            assertEquals(f.transactionId(), e.getString("transactionId"));
            assertEquals(f.scopeId(), e.getString("scopeId"));
            assertEquals(f.phase(), e.getString("phase"));
            assertEquals(f.rows(), e.getInt("rows"));
            assertEquals(f.state(), e.getString("state"));
        }
        assertThrows(
                java.nio.file.FileAlreadyExistsException.class,
                () -> OrderTransactions.run(dir, true));
    }

    private static List<String> states(List<OrderTransactions.Fact> facts, String phase) {
        return facts.stream()
                .filter(e -> e.phase().equals(phase))
                .map(OrderTransactions.Fact::state)
                .toList();
    }
}
