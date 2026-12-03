package demo;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** 重放本地固定请求。每个独立 JVM 只运行一种模式，只有夹具的两个既有方法可被观察。 */
public final class OrderRequestBenchmark {
    private record Request(byte[] body, byte[] expected) {}

    private final OrderRequestHandler handler;
    private final List<Request> requests;
    private final String mode;
    private final StringBuilder timings =
            new StringBuilder(
                    "phase\tcycles\topenNs\tworkNs\tstopNs\tsaveNs\tcloseNs\telapsedNs\tminNs\tmaxNs\n");
    private final StringBuilder histograms = new StringBuilder("phase\tbucket\trequests\n");

    private OrderRequestBenchmark(String mode) throws Exception {
        this.mode = mode;
        handler = new OrderRequestHandler();
        requests =
                Files.readAllLines(Path.of("../requests.tsv")).stream()
                        .map(
                                line -> {
                                    String[] cols = line.split("\t");
                                    return new Request(
                                            cols[0].getBytes(StandardCharsets.UTF_8),
                                            cols[1].getBytes(StandardCharsets.UTF_8));
                                })
                        .toList();
        if (requests.size() != 96)
            throw new IllegalArgumentException("Expected the fixed request corpus");
    }

    private static final class Latencies {
        final long[] counts = new long[64 * 32];
        long min = Long.MAX_VALUE, max;

        void add(long nanos) {
            long v = Math.max(1, nanos);
            int p = 63 - Long.numberOfLeadingZeros(v);
            counts[p * 32 + (int) ((v - (1L << p)) >> Math.max(0, p - 5))]++;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
    }

    private void replay(int cycles, Latencies samples) {
        for (int i = 0; i < cycles; i++) {
            for (Request request : requests) {
                long start = System.nanoTime();
                byte[] actual = handler.handle(request.body);
                long elapsed = System.nanoTime() - start;
                if (!Arrays.equals(actual, request.expected))
                    throw new IllegalStateException("Response differs from independent oracle");
                if (samples != null) samples.add(elapsed);
            }
        }
    }

    private void calibrate() throws Exception {
        long end = System.nanoTime() + 4_000_000_000L;
        while (System.nanoTime() < end) replay(1, null);
        var sampled = new Latencies();
        long start = System.nanoTime();
        int cycles = 0;
        while (System.nanoTime() - start < 3_000_000_000L) {
            replay(1, sampled);
            cycles++;
        }
        Files.writeString(
                Path.of("calibration.tsv"), cycles + "\t" + (System.nanoTime() - start) + "\n");
    }

    private void phase(String name, int cycles, boolean active) throws Exception {
        var samples = new Latencies();
        Path recording = Path.of(name + ".jfr").toAbsolutePath();
        boolean observe = active && (mode.equals("count") || mode.equals("detail"));
        long started = System.nanoTime();
        var window = observe ? ReceiptWatchAgent.Window.start(mode.equals("detail")) : null;
        long opened = System.nanoTime(), worked, stopped, saved;
        try {
            replay(cycles, samples);
            worked = System.nanoTime();
            if (window != null && window.stop())
                throw new IllegalStateException("Fixture window expired");
            stopped = System.nanoTime();
            if (window != null && !window.save(recording))
                throw new IllegalStateException("Unverified JFR");
            saved = System.nanoTime();
        } finally {
            if (window != null) window.close();
        }
        long closed = System.nanoTime();
        timings.append(name)
                .append('\t')
                .append(cycles)
                .append('\t')
                .append(opened - started)
                .append('\t')
                .append(worked - opened)
                .append('\t')
                .append(stopped - worked)
                .append('\t')
                .append(saved - stopped)
                .append('\t')
                .append(closed - saved)
                .append('\t')
                .append(closed - started)
                .append('\t')
                .append(samples.min)
                .append('\t')
                .append(samples.max)
                .append('\n');
        for (int i = 0; i < samples.counts.length; i++) {
            if (samples.counts[i] > 0)
                histograms
                        .append(name)
                        .append('\t')
                        .append(i)
                        .append('\t')
                        .append(samples.counts[i])
                        .append('\n');
        }
    }

    private void inspect(String name) throws Exception {
        Path file = Path.of(name + ".jfr");
        if (!Files.exists(file)) return;
        List<RecordedEvent> events = RecordingFile.readAllEvents(file);
        var output = new StringBuilder();
        if (mode.equals("count")) {
            events.sort(Comparator.comparing(RecordedEvent::getStartTime));
            output.append("time\tinvocations\n");
            for (var event : events)
                output.append(event.getStartTime())
                        .append('\t')
                        .append(event.getLong("invocations"))
                        .append('\n');
        } else {
            events.sort(Comparator.comparingInt(e -> e.getInt("sequence")));
            output.append("sequence\tphase\tinvocation\tparent\toffsetNs\tomitted\n");
            for (var event : events)
                output.append(event.getInt("sequence"))
                        .append('\t')
                        .append(event.getString("phase"))
                        .append('\t')
                        .append(event.getInt("invocation"))
                        .append('\t')
                        .append(event.getInt("parent"))
                        .append('\t')
                        .append(event.getLong("offsetNanos"))
                        .append('\t')
                        .append(event.getLong("omittedEntries"))
                        .append('\n');
        }
        Files.writeString(Path.of(name + "-events.tsv"), output);
    }

    private void run(int cycles) throws Exception {
        if (cycles == 0) {
            calibrate();
            return;
        }
        int control = Math.max(1, cycles / 4);
        replay(cycles, null);
        phase("warm", control, true);
        for (int n = 1; n <= 3; n++) {
            phase("before-" + n, control, false);
            phase("active-" + n, cycles, true);
        }
        phase("after", control, false);
        Files.writeString(Path.of("timings.tsv"), timings);
        Files.writeString(Path.of("histograms.tsv"), histograms);
        for (String name : List.of("warm", "active-1", "active-2", "active-3")) inspect(name);
    }

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 25
                || args.length != 2
                || !Set.of("baseline", "idle", "count", "detail").contains(args[0]))
            throw new IllegalArgumentException("Expected local JDK 25 benchmark");
        int cycles = Integer.parseInt(args[1]);
        if (cycles < 0 || cycles > 250_000 || cycles == 0 && !args[0].equals("baseline"))
            throw new IllegalArgumentException("Invalid fixed request count");
        var benchmark = new OrderRequestBenchmark(args[0]);
        System.out.println("READY");
        if (System.in.read() != '\n') throw new IllegalStateException("Missing start signal");
        benchmark.run(cycles);
        System.out.println("DONE");
        System.in.read();
    }
}
