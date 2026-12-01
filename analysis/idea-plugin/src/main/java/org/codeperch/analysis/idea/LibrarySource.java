package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.*;
import com.intellij.openapi.vfs.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;

/** 仅使用当前项目模块已附加的 sources，并分别校验原始字节与编辑器文本。 */
final class LibrarySource {
    record Binding(String module, String artifact, String path) {
        @Override
        public String toString() {
            return AnalysisWindow.msg("library.binding", module, artifact, path);
        }
    }

    private LibrarySource() {}

    static java.util.List<Binding> bindings(Project project, VirtualFile file) throws IOException {
        var choices =
                ReadAction.compute(
                        () -> {
                            var result = new LinkedHashSet<Binding>();
                            var index = ProjectFileIndex.getInstance(project);
                            if (!(file.getFileSystem() instanceof JarFileSystem)
                                    || !index.isInLibrarySource(file)) return result;
                            for (var entry : index.getOrderEntriesForFile(file)) {
                                if (!(entry instanceof LibraryOrderEntry library)
                                        || library.getLibraryName() == null) continue;
                                for (var root : entry.getFiles(OrderRootType.SOURCES)) {
                                    String path = VfsUtilCore.getRelativePath(file, root, '/');
                                    if (path != null)
                                        result.add(
                                                new Binding(
                                                        entry.getOwnerModule().getName(),
                                                        library.getLibraryName(),
                                                        path));
                                }
                            }
                            return result;
                        });
        if (choices.isEmpty()) throw new IOException("MISSING_LIBRARY_SOURCE");
        return choices.stream()
                .sorted(
                        java.util.Comparator.comparing(Binding::module)
                                .thenComparing(Binding::artifact)
                                .thenComparing(Binding::path))
                .toList();
    }

    static String rawDigest(VirtualFile file) throws Exception {
        if (!file.isValid() || file.isDirectory() || file.getLength() > SourceAnchor.MAX_BYTES)
            throw new IOException("UNAVAILABLE_LIBRARY_SOURCE");
        var jars = JarFileSystem.getInstance();
        var archive = jars.getVirtualFileForJar(file);
        var root = archive == null ? null : jars.getJarRootForLocalFile(archive);
        String entry = root == null ? null : VfsUtilCore.getRelativePath(file, root, '/');
        if (entry == null || archive == null || !archive.isInLocalFileSystem())
            throw new IOException("MISSING_LIBRARY_SOURCE");
        // 本机归档被同名替换后，IDE 仍可能显示旧的 VFS 缓存；两份内容须各自吻合。
        try (var zip = new java.util.zip.ZipFile(archive.toNioPath().toFile())) {
            var item = zip.getEntry(entry);
            if (item == null || item.isDirectory()) throw new IOException("SOURCE_DRIFT");
            try (var disk = zip.getInputStream(item);
                    var displayed = file.getInputStream()) {
                String actual = digest(disk);
                if (!actual.equals(digest(displayed))) throw new IOException("SOURCE_DRIFT");
                return actual;
            }
        }
    }

    private static String digest(java.io.InputStream input) throws Exception {
        byte[] bytes = input.readNBytes(SourceAnchor.MAX_BYTES + 1);
        if (bytes.length > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static VirtualFile resolve(Project project, Review.Anchor anchor) throws Exception {
        var origin = anchor.library();
        var binaries = new LinkedHashSet<java.nio.file.Path>();
        var files =
                ReadAction.compute(
                        () -> {
                            var candidates = new LinkedHashSet<VirtualFile>();
                            var module =
                                    ModuleManager.getInstance(project)
                                            .findModuleByName(origin.module());
                            if (module == null) return candidates;
                            for (var entry :
                                    ModuleRootManager.getInstance(module).getOrderEntries()) {
                                if (!(entry instanceof LibraryOrderEntry library)
                                        || !origin.artifact().equals(library.getLibraryName()))
                                    continue;
                                for (var classes : library.getFiles(OrderRootType.CLASSES)) {
                                    var archive =
                                            JarFileSystem.getInstance()
                                                    .getVirtualFileForJar(classes);
                                    if (archive != null && archive.isInLocalFileSystem())
                                        binaries.add(archive.toNioPath());
                                }
                                for (var root : library.getFiles(OrderRootType.SOURCES)) {
                                    var match = root.findFileByRelativePath(anchor.path());
                                    if (match != null
                                            && match.getFileSystem() instanceof JarFileSystem
                                            && VfsUtilCore.isAncestor(root, match, true))
                                        candidates.add(match);
                                }
                            }
                            return candidates;
                        });
        if (files.isEmpty()) {
            boolean drift = false;
            for (var path :
                    org.codeperch.analysis.core.SourceArchives.candidates(
                            origin.artifact(), java.util.List.copyOf(binaries))) {
                var archive = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
                var root =
                        archive == null
                                ? null
                                : JarFileSystem.getInstance().getJarRootForLocalFile(archive);
                var entry = root == null ? null : root.findFileByRelativePath(anchor.path());
                if (entry == null || !VfsUtilCore.isAncestor(root, entry, true)) continue;
                try {
                    if (origin.entrySha256().equals(rawDigest(entry))) files.add(entry);
                    else drift = true;
                } catch (IOException changed) {
                    if (!"SOURCE_DRIFT".equals(changed.getMessage())) throw changed;
                    drift = true;
                }
            }
            if (files.isEmpty() && drift) throw new IOException("SOURCE_DRIFT");
        }
        if (files.size() != 1)
            throw new IOException(
                    files.isEmpty() ? "MISSING_LIBRARY_SOURCE" : "AMBIGUOUS_LIBRARY_SOURCE");
        var file = files.getFirst();
        if (!origin.entrySha256().equals(rawDigest(file))) throw new IOException("SOURCE_DRIFT");
        return file;
    }
}
