package demo;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.jfr.consumer.RecordingFile;

/** 单独的成本诊断。边界取样复用既有基准的字节码，计量期间不逐笔取分配样本。 */
public final class OrderWindowCosts {
    private record Mark(long nanos, long application, long all) {}

    private record Row(int window, String phase, long nanos, long app, long jvm, long batches) {}

    private record Saved(Path path, long batches) {}

    private static final long SECOND = 1_000_000_000L;
    private final ThreadMXBean meter = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private final Object samples;
    private final Object scheduled;
    private final Field histogram;
    private final boolean binned;
    private final Map<String, long[]> histograms = new LinkedHashMap<>();
    private final Field batches;
    private final Field accepted;
    private final Method work;
    private final List<Row> rows = new ArrayList<>();
    private final List<Saved> files = new ArrayList<>();

    private OrderWindowCosts(boolean binned) throws Exception {
        this.binned = binned;
        // 只访问这个测试类的固定成员，保持正式基准及订单类的 SHA 可与历史逐字节复核。
        var type = Class.forName("demo.OrderObservationBenchmark$Samples");
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        samples = constructor.newInstance();
        scheduled = constructor.newInstance();
        histogram = type.getDeclaredField("histogram");
        histogram.setAccessible(true);
        batches = type.getDeclaredField("batches");
        accepted = type.getDeclaredField("accepted");
        batches.setAccessible(true);
        accepted.setAccessible(true);
        work =
                OrderObservationBenchmark.class.getDeclaredMethod(
                        "workUntil", long.class, type, type);
        work.setAccessible(true);
        if (!meter.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("Missing allocation meter");
        meter.setThreadAllocatedMemoryEnabled(true);
    }

    private Mark mark() {
        return new Mark(
                System.nanoTime(),
                meter.getCurrentThreadAllocatedBytes(),
                meter.getTotalThreadAllocatedBytes());
    }

    private void add(int n, String stage, Mark before, long count) {
        var after = mark();
        rows.add(
                new Row(
                        n,
                        stage,
                        after.nanos - before.nanos,
                        after.application - before.application,
                        after.all - before.all,
                        count));
    }

    private long runOrders(int n, String phase, long end) throws Exception {
        boolean measureBin = binned && n == 2;
        long[] distribution = (long[]) histogram.get(samples);
        long[] previousBins = measureBin ? distribution.clone() : null;
        long previous = batches.getLong(samples);
        var before = mark();
        work.invoke(null, end, samples, measureBin && phase.startsWith("bin-") ? scheduled : null);
        long count = batches.getLong(samples) - previous;
        add(n, phase, before, count);
        if (previousBins != null) {
            for (int i = 0; i < distribution.length; i++)
                previousBins[i] = distribution[i] - previousBins[i];
            histograms.put(phase, previousBins);
        }
        if (count <= 0 || accepted.getLong(samples) != 96 * batches.getLong(samples))
            throw new IllegalStateException("Order checksum mismatch");
        return count;
    }

    private long windowOrders(int n, long end) throws Exception {
        if (!binned || n != 2) return runOrders(n, "work", end);
        long total = 0;
        // 五个桶共用同一次开启和停止。首桶的计划边界包含打开录制所用时间。
        for (int bin = 1; bin <= 5; bin++) {
            total += runOrders(n, "bin-" + bin, end - (5 - bin) * 5 * SECOND);
        }
        return total;
    }

    private void observe(int n, String mode, long end) throws Exception {
        if (mode.equals("baseline") || mode.equals("idle")) {
            windowOrders(n, end);
            return;
        }
        var before = mark();
        var window = ReceiptWatchAgent.Window.start(mode.equals("detail"));
        add(n, "open", before, 0);
        try {
            long count = windowOrders(n, end);
            before = mark();
            if (window.stop()) throw new IllegalStateException("Unexpected expiry");
            add(n, "stop", before, 0);
            var path = Path.of("window-" + n + ".jfr").toAbsolutePath();
            before = mark();
            if (!window.save(path)) throw new IllegalStateException("Unverified window");
            add(n, "save", before, 0);
            files.add(new Saved(path, count));
        } finally {
            before = mark();
            window.close();
            add(n, "close", before, 0);
        }
    }

    private void run(String mode) throws Exception {
        long start = System.nanoTime();
        runOrders(1, "idle", start + 10 * SECOND / 3);
        observe(1, mode, start + 10 * SECOND / 3 + 3 * SECOND);
        runOrders(1, "idle", start + 10 * SECOND);
        start = System.nanoTime();
        if (binned) {
            var measured = mark();
            long initialBatches = batches.getLong(samples);
            long before = runOrders(2, "before", start + 5 * SECOND);
            var opened = mark();
            observe(2, mode, start + 30 * SECOND);
            long inWindow = batches.getLong(samples) - initialBatches - before;
            add(2, "scheduled", opened, inWindow);
            long after = runOrders(2, "after", System.nanoTime() + 5 * SECOND);
            add(2, "whole", measured, before + inWindow + after);
            var values = new StringBuilder("phase\tbucket\tbatches\n");
            for (var entry : histograms.entrySet()) {
                var counts = entry.getValue();
                for (int j = 0; j < counts.length; j++) {
                    if (counts[j] > 0)
                        values.append(entry.getKey())
                                .append('\t')
                                .append(j)
                                .append('\t')
                                .append(counts[j])
                                .append('\n');
                }
            }
            Files.writeString(Path.of("histograms.tsv"), values);
        } else {
            int n = 1;
            for (int seconds : new int[] {2, 10, 16}) {
                runOrders(++n, "idle", start + seconds * SECOND);
                observe(n, mode, start + (seconds + 3) * SECOND);
            }
            runOrders(n, "idle", start + 20 * SECOND);
        }
        var report = new StringBuilder("window\tphase\tnanos\tappBytes\tallBytes\tbatches\n");
        for (var row : rows)
            report.append(
                    "%d\t%s\t%d\t%d\t%d\t%d%n"
                            .formatted(
                                    row.window,
                                    row.phase,
                                    row.nanos,
                                    row.app,
                                    row.jvm,
                                    row.batches));
        Files.writeString(Path.of("phases.tsv"), report);
        var counts = new StringBuilder("window\tevents\tentries\tomitted\tnativeCount\n");
        for (int i = 0; i < files.size(); i++) {
            var saved = files.get(i);
            var events = RecordingFile.readAllEvents(saved.path());
            long retained = 0, omitted = 0, counter = 0;
            for (var e : events) {
                if (mode.equals("detail")) {
                    switch (e.getString("phase")) {
                        case "ENTER" -> retained++;
                        case "STOP" -> omitted = e.getLong("omittedEntries");
                    }
                } else counter = Math.max(counter, e.getLong("invocations"));
            }
            if (mode.equals("detail")
                            && (retained != 20
                                    || retained + omitted != 192 * saved.batches()
                                    || events.size() != 42)
                    || mode.equals("count")
                            && (counter <= 0
                                    || counter > 144 * saved.batches()
                                    || binned && counter != 144 * saved.batches()))
                throw new IllegalStateException("Order evidence mismatch");
            counts.append(
                    "%d\t%d\t%d\t%d\t%d%n"
                            .formatted(i + 1, events.size(), retained, omitted, counter));
        }
        Files.writeString(Path.of("events.tsv"), counts);
    }

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 25
                || (args.length != 1 && args.length != 2)
                || (args.length == 2 && !"bins".equals(args[1]))
                || !Set.of("baseline", "idle", "count", "detail").contains(args[0]))
            throw new IllegalArgumentException("Expected a fixed order diagnostic mode on JDK 25");
        System.out.println("READY");
        if (System.in.read() != '\n') throw new IllegalStateException("Missing measurement start");
        new OrderWindowCosts(args.length == 2).run(args[0]);
        System.out.println("DONE");
        System.in.read();
    }
}
