package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import demo.OrderTelemetry;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ObservedComparisonTest {
    @Test
    void pinPreservesScopedTraceFactsAndExportsOnlyTheProjection(@TempDir Path root)
            throws Exception {
        var imports = new RecordingImports(root, root);
        var ledger = new RunLedger(root, root);
        var run =
                new RunLedger.Launch(
                        UUID.randomUUID(), "c".repeat(64), "order", "Run", 4, 123, 1000);
        ledger.start(run);
        var reports = root.resolve("reports");
        OrderTelemetry.generate(reports, true);
        var a = imports.importFile(reports.resolve("A.json"));
        var b = imports.importFile(reports.resolve("B.json"));
        var diff =
                TraceComparison.compare(
                        a, a.spans().getFirst().traceId(), b, b.spans().getFirst().traceId());
        var pair =
                new ComparisonReference(
                        new ComparisonReference.Side(
                                a.importId(),
                                a.spans().getFirst().traceId(),
                                diff.leftSpan(),
                                run.runId()),
                        new ComparisonReference.Side(
                                b.importId(),
                                b.spans().getFirst().traceId(),
                                diff.rightSpan(),
                                run.runId()));
        var store = new ReviewStore(root, root);
        var base =
                Review.create(
                        new SourceAnchor("Demo.java", "0".repeat(64), 1, 1), "private question");
        store.save(base, 0, "");
        assertThrows(
                java.io.IOException.class, () -> store.pinComparison(base, "q1", pair, "private"));
        for (var r : List.of(a, b))
            ledger.saveSource(
                    new RecordingSource(
                            run.runId(),
                            123,
                            990,
                            1010,
                            1020,
                            r.source(),
                            "b".repeat(64),
                            r.fileSha256()));
        var otherProject =
                new ReviewStore(root, Files.createDirectory(root.resolve("another-project")));
        assertThrows(
                java.io.IOException.class,
                () -> otherProject.pinComparison(base, "q1", pair, "wrong project"));
        var site = store.fixtureSite(pair.left());
        assertEquals("src/main/java/demo/OrderTelemetry.java", site.path());
        assertTrue(site.fromLine() > 0);
        assertEquals(site.fromLine(), site.toLine());
        var missing =
                new ComparisonReference.Side(
                        a.importId(), pair.left().traceId(), "0".repeat(16), run.runId());
        assertThrows(java.io.IOException.class, () -> store.fixtureSite(missing));
        var pinned = store.pinComparison(base, "q1", pair, "private");
        var f = pinned.findings().getFirst();
        assertEquals("OBSERVED", f.status());
        assertEquals(2, pinned.revision());
        assertEquals("SOURCE", pinned.sourceFor("q1").kind());
        assertEquals(pair, store.comparison(base.analysisId(), f.evidenceIds().getFirst()));
        assertEquals(1L, pinned.evidence().getLast().comparison().leftRows());
        assertEquals(0L, pinned.evidence().getLast().comparison().rightRows());
        var safe = pinned.share("public", List.of("approved summary"));
        var exported = ReviewFile.encode(safe);
        var copy = Files.write(root.resolve("public.json"), exported);
        assertEquals(safe, ReviewFile.read(copy));
        for (String secret :
                List.of(
                        run.runId().toString(),
                        diff.leftSpan(),
                        a.fileSha256(),
                        a.spans().getFirst().traceId(),
                        "private")) assertFalse(Files.readString(copy).contains(secret));
        var bad =
                new Review.Finding(
                        "bad", "q1", "SOURCE_VERIFIED", "wrong", f.evidenceIds(), null, null, null);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ReviewFile.validate(
                                new Review(
                                        pinned.kind(),
                                        3,
                                        pinned.analysisId(),
                                        pinned.revision(),
                                        "q1",
                                        pinned.questions(),
                                        pinned.anchors(),
                                        pinned.evidence(),
                                        List.of(bad))));
        assertThrows(
                java.io.IOException.class, () -> store.pinComparison(base, "q1", pair, "stale"));
        assertEquals(pinned, store.read(base.analysisId()));
    }
}
