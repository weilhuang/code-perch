package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReceiptPolicyTest {
    @ParameterizedTest
    @CsvSource({"0,false", "1,true", "2,false"})
    void recordsExactlyOneAffectedRow(int rows, boolean expected) {
        assertEquals(expected, ReceiptPolicy.shouldRecord(rows));
    }
}
