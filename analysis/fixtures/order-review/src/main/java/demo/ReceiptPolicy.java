package demo;

public final class ReceiptPolicy {
    public static boolean shouldRecord(int affectedRows) {
        return affectedRows == 1;
    }
}
