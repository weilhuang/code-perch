package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** 核对夹具身份后，在项目索引之外持有一次性本机文件锁。 */
public final class FixtureWindowPermit implements AutoCloseable {
    private static final Set<String> LOCAL = Set.of("overlay", "ext4", "xfs", "btrfs", "tmpfs");
    private final FileChannel channel;
    private final SecureDirectoryStream<Path> directory;
    private final Path folder, name;
    private final Object fileKey, folderKey;

    private FixtureWindowPermit(
            FileChannel channel,
            SecureDirectoryStream<Path> directory,
            Path folder,
            Path name,
            Object fileKey,
            Object folderKey) {
        this.channel = channel;
        this.directory = directory;
        this.folder = folder;
        this.name = name;
        this.fileKey = fileKey;
        this.folderKey = folderKey;
    }

    public static FixtureWindowPermit issue(
            Path project, RunLedger.DebugLink link, UUID window, String classSha)
            throws IOException {
        if (link.end() != null || !classSha.matches("[0-9a-f]{64}"))
            throw new IOException("UNBOUND_WINDOW");
        var fs = project.getFileSystem();
        var real = project.toRealPath();
        Path temp = fs.getPath("/tmp");
        if (!LOCAL.contains(Files.getFileStore(real).type())
                || !LOCAL.contains(Files.getFileStore(temp).type()))
            throw new IOException("LOCAL_LOCK_UNSUPPORTED");
        try (var stream = Files.newDirectoryStream(real)) {
            if (!(stream instanceof SecureDirectoryStream<Path> root))
                throw new IOException("LOCAL_LOCK_UNSUPPORTED");
            try (var build =
                            root.newDirectoryStream(
                                    fs.getPath("build"), LinkOption.NOFOLLOW_LINKS);
                    var fixture =
                            build.newDirectoryStream(
                                    fs.getPath("codeperch-fixture"), LinkOption.NOFOLLOW_LINKS);
                    var dir =
                            fixture.newDirectoryStream(
                                    fs.getPath(
                                            "link-" + link.pid() + "-" + link.processStartedAt()),
                                    LinkOption.NOFOLLOW_LINKS)) {
                var attrs = dir.getFileAttributeView(PosixFileAttributeView.class);
                if (attrs == null
                        || !attrs.readAttributes()
                                .permissions()
                                .equals(PosixFilePermissions.fromString("rwx------")))
                    throw new IOException("UNVERIFIED_FIXTURE_DIRECTORY");
                var id = fs.getPath("identity");
                if (!dir.getFileAttributeView(
                                id, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                        .readAttributes()
                        .isRegularFile()) throw new IOException("UNVERIFIED_FIXTURE_BUILD");
                try (var handle =
                        dir.newByteChannel(
                                id, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                    if (!Arrays.equals(
                            Channels.newInputStream(handle).readNBytes(65),
                            classSha.getBytes(StandardCharsets.US_ASCII)))
                        throw new IOException("UNVERIFIED_FIXTURE_BUILD");
                }
            }
        }
        // POSIX 进程锁会受同一 JVM 关闭该文件的其他描述符影响。锁文件避开 IDEA 项目索引。
        Path folder = temp.resolve("codeperch-order-" + window);
        Files.createDirectory(
                folder,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var stream = Files.newDirectoryStream(folder);
        if (!(stream instanceof SecureDirectoryStream<Path> dir)) {
            stream.close();
            throw new IOException("LOCAL_LOCK_UNSUPPORTED");
        }
        Path name = fs.getPath("permit");
        Object folderKey =
                dir.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
        FileChannel channel = null;
        Object fileKey = null;
        try {
            var opened =
                    dir.newByteChannel(
                            name,
                            Set.of(
                                    StandardOpenOption.CREATE_NEW,
                                    StandardOpenOption.WRITE,
                                    LinkOption.NOFOLLOW_LINKS),
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rw-------")));
            if (!(opened instanceof FileChannel lockable)) {
                opened.close();
                throw new IOException("LOCAL_LOCK_UNSUPPORTED");
            }
            channel = lockable;
            fileKey =
                    dir.getFileAttributeView(
                                    name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                            .readAttributes()
                            .fileKey();
            if (fileKey == null || folderKey == null || channel.tryLock(0, 1, false) == null)
                throw new IOException("LOCAL_LOCK_UNSUPPORTED");
            var bytes =
                    StandardCharsets.US_ASCII.encode(
                            "CPW1 "
                                    + link.runId()
                                    + " "
                                    + link.id()
                                    + " "
                                    + link.pid()
                                    + " "
                                    + link.processStartedAt()
                                    + " "
                                    + window);
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(false);
            return new FixtureWindowPermit(channel, dir, folder, name, fileKey, folderKey);
        } catch (IOException | RuntimeException failure) {
            new FixtureWindowPermit(channel, dir, folder, name, fileKey, folderKey).close();
            throw failure;
        }
    }

    public void close() throws IOException {
        // 相对已打开的私有目录回收文件。用户移动或替换的条目保留原样。
        try (directory;
                channel) {
            if (channel != null) channel.close();
            if (fileKey != null
                    && fileKey.equals(
                            directory
                                    .getFileAttributeView(
                                            name,
                                            BasicFileAttributeView.class,
                                            LinkOption.NOFOLLOW_LINKS)
                                    .readAttributes()
                                    .fileKey())) directory.deleteFile(name);
            if (folderKey != null
                    && folderKey.equals(
                            Files.readAttributes(
                                            folder,
                                            BasicFileAttributes.class,
                                            LinkOption.NOFOLLOW_LINKS)
                                    .fileKey())) Files.delete(folder);
        } catch (NoSuchFileException | DirectoryNotEmptyException changed) {
            // 用户已移动、删除或更换过条目。
        }
    }
}
