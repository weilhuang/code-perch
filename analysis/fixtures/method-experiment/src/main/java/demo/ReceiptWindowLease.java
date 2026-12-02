package demo;

import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;

/** 只接受本夹具工作目录中、与当前进程完全匹配的单次本地许可。 */
final class ReceiptWindowLease implements AutoCloseable {
    final UUID window, connection;
    private final FileChannel channel;
    private boolean ended;

    private ReceiptWindowLease(UUID window, UUID connection, FileChannel channel) {
        this.window = window;
        this.connection = connection;
        this.channel = channel;
    }

    static Path prepare(long pid, long start) throws Exception {
        Path dir = ReceiptExperiment.outputDirectory().resolve("link-" + pid + "-" + start);
        Files.createDirectory(
                dir,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Files.writeString(
                dir.resolve("identity"),
                ReceiptExperiment.digest(
                        ReceiptWatch.class.getResourceAsStream("ReceiptWatch.class")),
                StandardOpenOption.CREATE_NEW);
        return dir;
    }

    static ReceiptWindowLease open(Path dir, String token, long pid, long start)
            throws IOException {
        UUID window = UUID.fromString(token);
        if (dir == null || !window.toString().equals(token))
            throw new IOException("Unverified window");
        Path privateDir = Path.of("/tmp", "codeperch-order-" + window);
        if (!Files.isDirectory(privateDir, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(privateDir, LinkOption.NOFOLLOW_LINKS)
                        .equals(PosixFilePermissions.fromString("rwx------"))
                || !Files.getOwner(privateDir, LinkOption.NOFOLLOW_LINKS)
                        .equals(Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("Permit absent");
        Path file = privateDir.resolve("permit");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Permit absent");
        var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try {
            var bytes = Channels.newInputStream(channel).readNBytes(193);
            if (bytes.length > 192) throw new IOException("Invalid permit");
            var fields = new String(bytes, StandardCharsets.US_ASCII).split(" ", -1);
            if (fields.length != 6
                    || !"CPW1".equals(fields[0])
                    || !UUID.fromString(fields[1]).toString().equals(fields[1])
                    || !Long.toString(pid).equals(fields[3])
                    || !Long.toString(start).equals(fields[4])
                    || !token.equals(fields[5])) throw new IOException("Unbound permit");
            var link = UUID.fromString(fields[2]);
            if (!link.toString().equals(fields[2])) throw new IOException("Unbound connection");
            var lease = new ReceiptWindowLease(window, link, channel);
            if (!lease.live()) throw new IOException("Ended permit");
            return lease;
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }

    synchronized boolean live() {
        if (ended) return false;
        try (var free = channel.tryLock(0, 1, true)) {
            if (free == null) return true;
        } catch (IOException | IllegalStateException unavailable) {
            // 失去锁能力也结束许可，重连不会使其重新生效。
        }
        ended = true;
        return false;
    }

    public synchronized void close() throws IOException {
        ended = true;
        channel.close();
    }
}
