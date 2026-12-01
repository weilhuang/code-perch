package org.codeperch.analysis.idea;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.*;
import com.intellij.openapi.vfs.*;
import org.codeperch.analysis.core.Review;
import org.codeperch.analysis.core.SourceAnchor;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashSet;

/** 仅使用当前项目模块已附加的 sources，并分别校验原始字节与编辑器文本。 */
final class LibrarySource {
    record Binding(String module, String artifact, String path) {}
    private LibrarySource() {}

    static Binding binding(Project project, VirtualFile file) throws IOException {
        var choices = ReadAction.compute(() -> {
            var result = new LinkedHashSet<Binding>();
            var index = ProjectFileIndex.getInstance(project);
            if (!(file.getFileSystem() instanceof JarFileSystem) || !index.isInLibrarySource(file)) return result;
            for (var entry : index.getOrderEntriesForFile(file)) {
                if (!(entry instanceof LibraryOrderEntry library) || library.getLibraryName() == null) continue;
                for (var root : entry.getFiles(OrderRootType.SOURCES)) {
                    String path = VfsUtilCore.getRelativePath(file, root, '/');
                    if (path != null) result.add(new Binding(entry.getOwnerModule().getName(), library.getLibraryName(), path));
                }
            }
            return result;
        });
        if (choices.size() != 1) throw new IOException(choices.isEmpty() ? "MISSING_LIBRARY_SOURCE" : "AMBIGUOUS_LIBRARY_SOURCE");
        return choices.getFirst();
    }

    static String rawDigest(VirtualFile file) throws Exception {
        if (!file.isValid() || file.isDirectory() || file.getLength() > SourceAnchor.MAX_BYTES) throw new IOException("UNAVAILABLE_LIBRARY_SOURCE");
        try (var input = file.getInputStream()) {
            byte[] bytes = input.readNBytes(SourceAnchor.MAX_BYTES + 1);
            if (bytes.length > SourceAnchor.MAX_BYTES) throw new IOException("LIMIT_EXCEEDED");
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
    }

    static VirtualFile resolve(Project project, Review.Anchor anchor) throws Exception {
        var origin = anchor.library();
        var files = ReadAction.compute(() -> {
            var candidates = new LinkedHashSet<VirtualFile>();
            var module = ModuleManager.getInstance(project).findModuleByName(origin.module());
            if (module == null) return candidates;
            for (var entry : ModuleRootManager.getInstance(module).getOrderEntries()) {
                if (!(entry instanceof LibraryOrderEntry library) || !origin.artifact().equals(library.getLibraryName())) continue;
                for (var root : library.getFiles(OrderRootType.SOURCES)) {
                    var match = root.findFileByRelativePath(anchor.path());
                    if (match != null && match.getFileSystem() instanceof JarFileSystem && VfsUtilCore.isAncestor(root, match, true))
                        candidates.add(match);
                }
            }
            return candidates;
        });
        if (files.size() != 1) throw new IOException(files.isEmpty() ? "MISSING_LIBRARY_SOURCE" : "AMBIGUOUS_LIBRARY_SOURCE");
        var file = files.getFirst();
        if (!origin.entrySha256().equals(rawDigest(file))) throw new IOException("SOURCE_DRIFT");
        return file;
    }
}
