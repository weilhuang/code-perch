package org.codeperch.analysis.core;

import java.util.Set;

/** 分享投影仅含订单夹具操作及允许的整数，不包含运行、trace 或文件身份。 */
public record ObservedComparison(
        String kind,
        String left,
        String right,
        Long leftRows,
        Long rightRows,
        boolean missingRows) {
    private static final Set<String> OPERATIONS =
            Set.of("applyPayment", "markPaid", "commit", "rollback", "recordReceipt");

    public ObservedComparison {
        if (!Set.of("OBSERVED_ROW_COUNT", "OBSERVED_PATH").contains(kind)
                || (left == null && right == null)
                || (left != null && !OPERATIONS.contains(left))
                || (right != null && !OPERATIONS.contains(right))
                || (leftRows != null && leftRows < 0)
                || (rightRows != null && rightRows < 0))
            throw new IllegalArgumentException("INVALID_OBSERVATION");
        if (kind.equals("OBSERVED_PATH") && java.util.Objects.equals(left, right))
            throw new IllegalArgumentException("INVALID_OBSERVATION");
        if (kind.equals("OBSERVED_ROW_COUNT")
                && (!"markPaid".equals(left)
                        || !left.equals(right)
                        || leftRows == null
                        || rightRows == null
                        || leftRows.equals(rightRows)
                        || missingRows)) throw new IllegalArgumentException("INVALID_OBSERVATION");
    }

    public static ObservedComparison of(TraceComparison.Result r) {
        return new ObservedComparison(
                r.kind(), r.left(), r.right(), r.leftRows(), r.rightRows(), r.missingRows());
    }
}
