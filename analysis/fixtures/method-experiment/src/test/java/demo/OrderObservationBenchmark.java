package demo;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import jdk.jfr.consumer.RecordingFile;

/** 在四个自建测试 JVM 中重放相同订单和窗口时间表。 */
public final class OrderObservationBenchmark {
    private static final int ORDERS = 144;
    private static final long SECOND = 1_000_000_000L;
    private final String mode;
    private final List<Interval> intervals = new ArrayList<>();

    private OrderObservationBenchmark(String mode) {
        this.mode = mode;
    }

    private static int batch() {
        int accepted = 0;
        for (int i = 0; i < ORDERS; i++) if (ReceiptWatch.review(i % 3)) accepted++;
        return accepted;
    }

    private static final class Samples {
        // 每个二进制量级 32 个桶，分位数取整批耗时的桶上界。
        final long[] histogram = new long[64 * 32];
        long batches, accepted, nanos;

        void add(long elapsed, int outcome) {
            long v = Math.max(1, elapsed);
            int power = 63 - Long.numberOfLeadingZeros(v);
            long unit = 1L << Math.max(0, power - 5);
            histogram[power * 32 + (int) ((v - (1L << power)) / unit)]++;
            batches++;
            accepted += outcome;
        }

        void write(String scope) throws Exception {
            if (batches == 0 || accepted != batches * 96)
                throw new IllegalStateException("Order checksum mismatch");
            Files.writeString(
                    Path.of(scope + ".tsv"), batches + "\t" + accepted + "\t" + nanos + "\n");
            var rows = new StringBuilder();
            for (int i = 0; i < histogram.length; i++) {
                if (histogram[i] > 0) rows.append(i).append('\t').append(histogram[i]).append('\n');
            }
            Files.writeString(Path.of(scope + "-hist.tsv"), rows);
        }
    }

    private static void workUntil(long deadline, Samples all, Samples selected) {
        while (System.nanoTime() < deadline) {
            long start = System.nanoTime();
            int outcome = batch();
            long latency = System.nanoTime() - start;
            all.add(latency, outcome);
            if (selected != null) selected.add(latency, outcome);
        }
    }

    private record Interval(int number, long batches, long elapsed, Path file) {}

    private void observe(long end, Samples all, Samples selected) throws Exception {
        int number = intervals.size() + 1;
        if (number > 4) throw new IllegalStateException("Window budget exhausted");
        long before = all.batches, start = System.nanoTime();
        Path file = null;
        if (mode.equals("count") || mode.equals("detail")) {
            try (var window = ReceiptWatchAgent.Window.start(mode.equals("detail"))) {
                workUntil(end, all, selected);
                window.stop();
                file = Path.of("window-" + number + ".jfr").toAbsolutePath();
                if (!window.save(file))
                    throw new IllegalStateException("Unverified observation file");
            }
        } else {
            workUntil(end, all, selected);
        }
        long elapsed = System.nanoTime() - start;
        if (selected != null) selected.nanos += elapsed;
        intervals.add(new Interval(number, all.batches - before, elapsed, file));
    }

    private void writeInterval(Interval interval) throws Exception {
        long retained = 0, omitted = 0, counter = 0;
        int events = 0;
        if (interval.file != null) {
            var rows = RecordingFile.readAllEvents(interval.file);
            events = rows.size();
            for (var event : rows) {
                if (mode.equals("detail")) {
                    switch (event.getString("phase")) {
                        case "ENTER" -> retained++;
                        case "STOP" -> omitted = event.getLong("omittedEntries");
                    }
                } else {
                    counter = Math.max(counter, event.getLong("invocations"));
                }
            }
            if (mode.equals("detail")
                    && (retained != 20
                            || retained + omitted != interval.batches * 192
                            || events != 42))
                throw new IllegalStateException("Detailed order accounting mismatch");
            if (mode.equals("count") && counter == 0)
                throw new IllegalStateException("No actual JDK counter");
        }
        Files.writeString(
                Path.of("windows.tsv"),
                interval.number
                        + "\t"
                        + interval.batches
                        + "\t"
                        + interval.elapsed
                        + "\t"
                        + events
                        + "\t"
                        + retained
                        + "\t"
                        + omitted
                        + "\t"
                        + counter
                        + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    private void run(String profile) throws Exception {
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        if (!bean.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Allocation metrics unavailable");
        bean.setThreadAllocatedMemoryEnabled(true);
        boolean smoke = profile.equals("smoke");
        long warm = (smoke ? 10 : 120) * SECOND, measure = (smoke ? 20 : 300) * SECOND;
        long span = (smoke ? 3 : profile.equals("brief") ? 5 : 25) * SECOND;
        var discarded = new Samples();
        long start = System.nanoTime();
        workUntil(start + warm / 3, discarded, null);
        observe(start + warm / 3 + span, discarded, null);
        workUntil(start + warm, discarded, null);
        long warmed = System.nanoTime() - start;
        var all = new Samples();
        var scheduled = new Samples();
        long totalBefore = bean.getTotalThreadAllocatedBytes();
        long appBefore = bean.getCurrentThreadAllocatedBytes();
        if (totalBefore < 0 || appBefore < 0)
            throw new IllegalStateException("Allocation measurements disabled");
        start = System.nanoTime();
        for (int tenth : new int[] {1, 5, 8}) {
            long open = start + measure * tenth / 10;
            workUntil(open, all, null);
            observe(open + span, all, scheduled);
        }
        workUntil(start + measure, all, null);
        all.nanos = System.nanoTime() - start;
        long appAllocated = bean.getCurrentThreadAllocatedBytes() - appBefore;
        long allocated = bean.getTotalThreadAllocatedBytes() - totalBefore;
        all.write("whole");
        scheduled.write("scheduled");
        Files.writeString(
                Path.of("allocation.tsv"),
                appAllocated + "\t" + allocated + "\t" + discarded.batches + "\t" + warmed + "\n");
        for (var interval : intervals) writeInterval(interval);
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        Files.writeString(
                Path.of("runtime.tsv"),
                System.getProperty("java.runtime.version")
                        + "\t"
                        + heap.getInit()
                        + "\t"
                        + heap.getMax()
                        + "\n");
    }

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 25
                || args.length != 2
                || !Set.of("baseline", "idle", "count", "detail").contains(args[0])
                || !Set.of("smoke", "full", "brief").contains(args[1]))
            throw new IllegalArgumentException("Use a fixed JDK 25 fixture benchmark mode");
        System.out.println("READY");
        if (System.in.read() != '\n') throw new IllegalStateException("Missing measurement start");
        new OrderObservationBenchmark(args[0]).run(args[1]);
        System.out.println("DONE");
        System.in.read();
    }
}
