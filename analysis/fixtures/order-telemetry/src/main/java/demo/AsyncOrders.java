package demo;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import io.opentelemetry.exporter.logging.otlp.OtlpJsonLoggingSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

/** 一个真实工作线程依次处理两个 Future；只有第一项携带队列 span 的显式链接。 */
public final class AsyncOrders {
    public record Result(long submitThread, List<Long> workers, List<Integer> values) {}

    private record Pending(CompletableFuture<Integer> value, SpanContext method) {}

    private static Span start(Tracer tracer, String name, SpanContext parent) {
        var builder =
                tracer.spanBuilder(name)
                        .setAttribute("code.function.name", "demo.AsyncOrders." + name);
        if (parent == null) builder.setNoParent();
        else builder.setParent(Context.root().with(Span.wrap(parent)));
        return builder.startSpan();
    }

    private static Pending submit(
            Tracer tracer,
            ExecutorService executor,
            CountDownLatch returned,
            List<Long> observedThreads,
            boolean link,
            int value) {
        var call = start(tracer, "submit", null);
        try {
            var future = new CompletableFuture<Integer>();
            var queued = start(tracer, "enqueue", call.getSpanContext());
            try {
                var queueId = queued.getSpanContext();
                executor.execute(
                        () -> {
                            try {
                                if (!returned.await(10, TimeUnit.SECONDS))
                                    throw new IllegalStateException("FUTURES_NOT_RETURNED");
                                var builder =
                                        tracer.spanBuilder("execute")
                                                .setNoParent()
                                                .setAttribute(
                                                        "code.function.name",
                                                        "demo.AsyncOrders.execute");
                                if (link)
                                    builder.addLink(
                                            queueId,
                                            Attributes.of(
                                                    AttributeKey.stringKey("fixture.private"),
                                                    "PRIVATE_ASYNC_LINK_SENTINEL"));
                                var work = builder.startSpan();
                                try {
                                    observedThreads.add(Thread.currentThread().threadId());
                                    var done =
                                            start(tracer, "completeFuture", work.getSpanContext());
                                    try {
                                        future.complete(value);
                                    } finally {
                                        done.end();
                                    }
                                } finally {
                                    work.end();
                                }
                            } catch (InterruptedException stopped) {
                                Thread.currentThread().interrupt();
                                future.completeExceptionally(stopped);
                            } catch (RuntimeException failed) {
                                future.completeExceptionally(failed);
                            }
                        });
            } finally {
                queued.end();
            }
            return new Pending(future, call.getSpanContext());
        } finally {
            call.end();
        }
    }

    public static Result run(Path newDirectory) throws Exception {
        var folder = Files.createDirectory(newDirectory);
        var batches = Collections.synchronizedList(new ArrayList<String>());
        var logger = Logger.getLogger(OtlpJsonLoggingSpanExporter.class.getName());
        var handler =
                new Handler() {
                    @Override
                    public void publish(LogRecord r) {
                        batches.add(r.getMessage());
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        synchronized (OrderTelemetry.class) {
            boolean previous = logger.getUseParentHandlers();
            logger.setUseParentHandlers(false);
            logger.addHandler(handler);
            try (var provider =
                            SdkTracerProvider.builder()
                                    .addSpanProcessor(
                                            SimpleSpanProcessor.create(
                                                    OtlpJsonLoggingSpanExporter.create()))
                                    .build();
                    var worker = Executors.newSingleThreadExecutor()) {
                var tracer = provider.get("codeperch-async-fixture");
                var returned = new CountDownLatch(1);
                var observedThreads = new ArrayList<Long>();
                var one = submit(tracer, worker, returned, observedThreads, true, 1);
                start(tracer, "receivedFuture", one.method()).end();
                var two = submit(tracer, worker, returned, observedThreads, false, 0);
                start(tracer, "receivedFuture", two.method()).end();
                if (one.value().isDone() || two.value().isDone())
                    throw new IllegalStateException("EARLY_COMPLETION");
                returned.countDown();
                var values =
                        List.of(
                                one.value().get(15, TimeUnit.SECONDS),
                                two.value().get(15, TimeUnit.SECONDS));
                worker.shutdown();
                if (!worker.awaitTermination(10, TimeUnit.SECONDS))
                    throw new IllegalStateException("WORKER_TIMEOUT");
                Files.writeString(
                        folder.resolve("async.json"),
                        "{\"resourceSpans\":[" + String.join(",", batches) + "]}",
                        StandardOpenOption.CREATE_NEW);
                return new Result(
                        Thread.currentThread().threadId(), List.copyOf(observedThreads), values);
            } finally {
                logger.removeHandler(handler);
                logger.setUseParentHandlers(previous);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1)
            throw new IllegalArgumentException("Expected a new fixture directory");
        var result = run(Path.of(args[0]));
        System.out.println(
                "submitThread="
                        + result.submitThread()
                        + " workers="
                        + result.workers()
                        + " values="
                        + result.values());
    }
}
