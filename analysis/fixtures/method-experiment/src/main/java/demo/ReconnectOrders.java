package demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** 每个夹具进程只执行四笔固定订单。创建对应的空文件即可放行下一笔。 */
public final class ReconnectOrders {
    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No fixture arguments");
        var process = ProcessHandle.current();
        var root = Path.of("build", "codeperch-fixture");
        Files.createDirectories(root);
        var dir =
                Files.createDirectory(
                        root.resolve(
                                "reconnect-"
                                        + process.pid()
                                        + "-"
                                        + process.info()
                                                .startInstant()
                                                .orElseThrow()
                                                .toEpochMilli()));
        int[] rows = {1, 2, 0, 1};
        System.out.println("Order fixture / 订单夹具 · " + dir);
        for (int n = 1; n <= rows.length; n++) {
            System.out.println("Ready / 待处理 order-" + n);
            Path next = dir.resolve("order-" + n);
            long start = System.nanoTime();
            while (!Files.isRegularFile(next)) {
                if (Files.isRegularFile(dir.resolve("finish"))
                        || System.nanoTime() - start >= Duration.ofMinutes(10).toNanos()) return;
                Thread.sleep(50);
            }
            boolean accepted = review(rows[n - 1]);
            Files.writeString(dir.resolve("result-" + n), rows[n - 1] + " " + accepted);
        }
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
