import java.nio.file.Path;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/** 两个批次总数事件，没有请求或线程之间的因果标识。 */
class AggregateRecording {
    @Name("demo.CodePerchAggregate")
    static class Batch extends Event {
        long completed;
        String privateNote;
    }

    public static void main(String[] args) throws Exception {
        try (var recording = new Recording()) {
            recording.enable(Batch.class).withoutStackTrace();
            recording.start();
            for (int count : new int[] {31, 72}) {
                var batch = new Batch();
                batch.completed = count;
                batch.privateNote = "PRIVATE_AGGREGATE_SENTINEL";
                batch.commit();
            }
            recording.stop();
            recording.dump(Path.of(args[0]));
        }
    }
}
