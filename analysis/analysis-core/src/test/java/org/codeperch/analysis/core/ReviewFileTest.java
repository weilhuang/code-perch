package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewFileTest {
    @TempDir Path temp;

    @Test
    void rejectsUnsharedFieldsWrongKindsExtraJsonAndDanglingReferences() throws Exception {
        Path sample = Path.of("../verification/examples/order-review.codeperch-analysis.json");
        var canonical = Files.readString(sample);
        assertEquals(2, ReviewFile.read(sample).revision());
        var invalid = temp.resolve("bad.json");
        for (var changed :
                new String[] {
                    canonical.replaceFirst("\\{", "{\"rawTrace\":\"PRIVATE\","),
                    canonical.replace("DOCUMENT_UTF8", "UNKNOWN"),
                    canonical.replace("src/main/java/demo/ReceiptPolicy.java", "../other.java"),
                    canonical.replace("INFERRED", "OBSERVED"),
                    canonical.replace("\"anchorId\" : \"a1\"", "\"anchorId\" : \"a7\""),
                    canonical.replace("\"revision\" : 2", "\"revision\" : 1, \"revision\" : 2"),
                    canonical + " {}"
                }) {
            assertNotEquals(canonical, changed);
            Files.writeString(invalid, changed);
            assertThrows(IOException.class, () -> ReviewFile.read(invalid));
        }
        Files.write(invalid, new byte[ReviewFile.MAX_SIZE + 1]);
        assertThrows(IOException.class, () -> ReviewFile.read(invalid));
    }
}
