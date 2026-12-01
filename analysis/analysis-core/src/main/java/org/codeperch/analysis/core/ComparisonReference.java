package org.codeperch.analysis.core;

import java.util.UUID;

/** 仅存于项目的私有修订库。复查时逐侧重读导入，重新核对运行和 span。 */
public record ComparisonReference(Side left, Side right) {
    public record Side(String importId, String traceId, String spanId, UUID runId) {
        public Side {
            if (importId == null
                    || !importId.matches("OTLP_JSON-[0-9a-f]{64}")
                    || traceId == null
                    || !traceId.matches("[0-9a-f]{32}")
                    || (spanId != null && !spanId.matches("[0-9a-f]{16}"))
                    || runId == null) throw new IllegalArgumentException("INVALID_OBSERVATION");
        }
    }

    public ComparisonReference {
        if (left == null
                || right == null
                || (left.importId().equals(right.importId())
                        && left.traceId().equals(right.traceId())))
            throw new IllegalArgumentException("INVALID_OBSERVATION");
    }

    public ObservedComparison verify(RecordingImports imports, RunLedger ledger)
            throws java.io.IOException {
        var a = verified(left, imports, ledger);
        var b = verified(right, imports, ledger);
        var result = TraceComparison.compare(a, left.traceId(), b, right.traceId());
        if (!java.util.Objects.equals(result.leftSpan(), left.spanId())
                || !java.util.Objects.equals(result.rightSpan(), right.spanId()))
            throw new java.io.IOException("OBSERVATION_MISMATCH");
        return ObservedComparison.of(result);
    }

    public static SourceAnchor fixtureSite(Side side, RecordingImports imports, RunLedger ledger)
            throws java.io.IOException {
        var recording = verified(side, imports, ledger);
        if (side.spanId() == null) return null;
        var span =
                recording.spans().stream()
                        .filter(
                                s ->
                                        side.traceId().equals(s.traceId())
                                                && side.spanId().equals(s.spanId()))
                        .findFirst()
                        .orElseThrow(() -> new java.io.IOException("OBSERVATION_MISMATCH"));
        return span.fixtureSite() == null ? null : span.fixtureSite().anchor();
    }

    private static RuntimeRecording verified(Side side, RecordingImports imports, RunLedger ledger)
            throws java.io.IOException {
        var origins = ledger.sources(side.importId());
        if (origins.size() != 1 || !origins.getFirst().runId().equals(side.runId()))
            throw new java.io.IOException("UNVERIFIED_RUNTIME_SOURCE");
        return imports.load(side.importId());
    }
}
