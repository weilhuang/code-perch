package demo;

import java.nio.file.Files;
import java.nio.file.Path;

/** 断在独立的检查点，让调用方分别完成替换前后的两次真实调用。 */
public final class HotSwapOrders {
    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of("order-pid"), Long.toString(ProcessHandle.current().pid()));
        boolean first = review(1);
        Files.writeString(Path.of("first-result"), Boolean.toString(first));
        boolean second = review(1);
        Files.writeString(Path.of("order-results"), first + "," + second);
    }

    static boolean review(int affectedRows) {
        return Checkpoint.rows(affectedRows) == 1;
    }

    static final class Checkpoint {
        static int rows(int affectedRows) {
            return affectedRows;
        }
    }
}
