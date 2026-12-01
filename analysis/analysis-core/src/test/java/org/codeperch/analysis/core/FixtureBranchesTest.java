package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureBranchesTest {
    @Test
    void nativeStackAndDefinitionCoverageGateSameLineConditionMapping(@TempDir Path dir)
            throws Exception {
        var source = Path.of(System.getProperty("codeperch.branch.source"));
        var classes = Files.createDirectory(dir.resolve("classes"));
        var dependencies = System.getProperty("codeperch.test.classpath");
        assertEquals(
                0,
                ToolProvider.getSystemJavaCompiler()
                        .run(
                                null,
                                null,
                                null,
                                "--release",
                                "21",
                                "-g:source,lines",
                                "-classpath",
                                dependencies,
                                "-d",
                                classes.toString(),
                                source.toString()));
        var imports = new RecordingImports(dir, Files.createDirectory(dir.resolve("project")));
        for (boolean covered : List.of(true, false)) {
            var output = dir.resolve(covered ? "covered" : "unknown");
            var command =
                    new ArrayList<>(
                            List.of(
                                    Path.of(System.getProperty("java.home"), "bin", "java")
                                            .toString(),
                                    "-XX:+DisableAttachMechanism",
                                    "-cp",
                                    classes + java.io.File.pathSeparator + dependencies,
                                    "demo.branch.BranchRun",
                                    output.toString(),
                                    SourceAnchor.digest(Files.readString(source))));
            if (!covered) command.add("--no-redefinition-events");
            var process = new ProcessBuilder(command).redirectErrorStream(true).start();
            try {
                assertTrue(process.waitFor(40, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            var recording = imports.importFile(output.resolve("branches.jfr"));
            var data =
                    recording.eventTypes().stream()
                            .filter(t -> t.branches() != null)
                            .findFirst()
                            .orElseThrow()
                            .branches();
            assertEquals(0, data.ignored());
            assertFalse(data.more());
            assertEquals(
                    List.of(5, 16, 23, 17, 17),
                    data.hits().stream().map(FixtureBranches.Hit::bci).toList());
            assertEquals(
                    List.of(5, 5, 5, 9, 9),
                    data.hits().stream().map(FixtureBranches.Hit::line).toList());
            var outcomes = data.hits().stream().map(FixtureBranches.Hit::mapping).toList();
            assertEquals(
                    covered
                            ? List.of(
                                    FixtureBranches.Mapping.NEGATIVE,
                                    FixtureBranches.Mapping.ZERO,
                                    FixtureBranches.Mapping.POSITIVE,
                                    FixtureBranches.Mapping.SHARED_SUCCESSOR,
                                    FixtureBranches.Mapping.SHARED_SUCCESSOR)
                            : Collections.nCopies(5, FixtureBranches.Mapping.EPOCH_UNKNOWN),
                    outcomes);
            assertEquals(recording, imports.load(recording.importId()));
        }
    }
}
