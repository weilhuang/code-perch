package demo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import jdk.jfr.consumer.RecordingFile;

/** 自建 JVM 中交叉核对满额后的单写线程、其他线程与封存边界。 */
public final class ReceiptWatchSaturation {
    private static void orders(int value, int count) {
        for (int i = 0; i < count; i++)
            if (!ReceiptWatch.review(value)) throw new AssertionError("Order rejected");
    }

    private static long recorded(Path path, String terminal) throws Exception {
        var events =
                RecordingFile.readAllEvents(path).stream()
                        .sorted(Comparator.comparingInt(e -> e.getInt("sequence")))
                        .toList();
        if (events.size() != 42
                || !events.getFirst().getString("phase").equals("OPEN")
                || !events.getLast().getString("phase").equals(terminal)
                || events.stream().filter(e -> "ENTER".equals(e.getString("phase"))).count() != 20
                || events.stream().filter(e -> "RETURN".equals(e.getString("phase"))).count() != 20)
            throw new AssertionError("Lost retained boundaries");
        return 20 + events.getLast().getLong("omittedEntries");
    }

    public static void main(String[] args) throws Exception {
        var first = Path.of("concurrent.jfr").toAbsolutePath();
        try (var window = ReceiptWatchAgent.Window.start(true);
                var pool = Executors.newFixedThreadPool(3)) {
            orders(1, 20);
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 3; i++)
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    orders(2, 8192);
                                    return null;
                                }));
            start.countDown();
            orders(2, 8192);
            for (var future : futures) future.get(15, TimeUnit.SECONDS);
            window.stop();
            orders(1, 270);
            if (!window.save(first) || recorded(first, "STOP") != 20 + 4 * 8192 * 2)
                throw new AssertionError("Incorrect saturated count");
        }
        var second = Path.of("race.jfr").toAbsolutePath();
        var ready = new CountDownLatch(1);
        var stop = new AtomicBoolean();
        var started = new AtomicLong();
        var completed = new AtomicLong();
        try (var pool = Executors.newSingleThreadExecutor();
                var window = ReceiptWatchAgent.Window.start(true)) {
            var producer =
                    pool.submit(
                            () -> {
                                while (!stop.get()) {
                                    started.incrementAndGet();
                                    orders(1, 1);
                                    if (completed.incrementAndGet() == 1000) ready.countDown();
                                }
                            });
            long before, after;
            try {
                if (!ready.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("Producer stalled");
                before = completed.get();
                window.stop();
                after = started.get();
            } finally {
                stop.set(true);
            }
            producer.get(10, TimeUnit.SECONDS);
            if (!window.save(second)) throw new AssertionError("Missing sealed file");
            long captured = recorded(second, "STOP");
            if (captured < before || captured > after)
                throw new AssertionError("Seal boundary count " + captured);
        }
    }

    /** 由父测试持有文件许可，特意在下一次显式 stop 前执行断线后的订单。 */
    public static final class Connected {
        public static void main(String[] args) throws Exception {
            var process = ProcessHandle.current();
            long start = process.info().startInstant().orElseThrow().toEpochMilli();
            var dir = ReceiptWindowLease.prepare(process.pid(), start);
            System.out.println("Ready for fixture grant");
            try (var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
                    var lease =
                            ReceiptWindowLease.open(dir, input.readLine(), process.pid(), start);
                    var window = ReceiptWatchAgent.Window.start(true, lease)) {
                orders(1, 24);
                System.out.println("24 orders completed");
                if (!"resume".equals(input.readLine())) throw new AssertionError("Missing resume");
                orders(1, 37);
                window.stop();
                var file = Path.of("linked-cap.jfr").toAbsolutePath();
                if (!window.save(file) || recorded(file, "LINK_ENDED") != 24)
                    throw new AssertionError("Counted an order after the capped grant ended");
            }
        }
    }
}
