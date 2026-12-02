package demo;

/** 同一个测试类有三个签名。两个实例方法使用本次启动创建的同一对象。 */
public final class ReceiptVariants implements ReceiptRoutes.BoxedRule {
    private final long expectedRows;

    ReceiptVariants(long expectedRows) {
        this.expectedRows = expectedRows;
    }

    public static boolean shouldRecord(int rows) {
        return rows == 1;
    }

    public boolean shouldRecord(long rows) {
        return rows == expectedRows;
    }

    @Override
    public boolean shouldRecord(Integer rows) {
        return rows.longValue() == expectedRows;
    }
}
