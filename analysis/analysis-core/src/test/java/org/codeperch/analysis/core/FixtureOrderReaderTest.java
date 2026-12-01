package org.codeperch.analysis.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FixtureOrderReaderTest {
    @TempDir Path root;

    @Test
    void opensOnlyFreshReadOnlyConnectionsToTheGeneratedTenant() throws Exception {
        var path = root.resolve(FixtureOrderReader.RELATIVE_FILE);
        demo.OrderTelemetry.generate(path.getParent(), true);
        Driver driver = DriverManager.getDriver("jdbc:sqlite:");
        var url = "jdbc:sqlite:" + path.toUri();
        try (var write = DriverManager.getConnection(url);
                var statement = write.createStatement()) {
            statement.execute(
                    "ALTER TABLE orders ADD COLUMN private_note TEXT DEFAULT 'FIXTURE_PRIVATE'");
            assertEquals(
                    "PAID",
                    FixtureOrderReader.read(
                                    root, driver, "training", 1001, FixtureOrderReader.Column.STATE)
                            .value());
            assertNull(
                    FixtureOrderReader.read(
                                    root, driver, "training", 1003, FixtureOrderReader.Column.STATE)
                            .value());
            assertEquals(
                    "ROW_SCOPE_DENIED",
                    assertThrows(
                                    IOException.class,
                                    () ->
                                            FixtureOrderReader.read(
                                                    root,
                                                    driver,
                                                    "other",
                                                    1001,
                                                    FixtureOrderReader.Column.STATE))
                            .getMessage());
            assertEquals(
                    "1001",
                    FixtureOrderReader.read(
                                    root, driver, "training", 1001, FixtureOrderReader.Column.ID)
                            .value());
            statement.execute("BEGIN EXCLUSIVE");
            try {
                assertEquals(
                        "DATABASE_TIMEOUT",
                        assertThrows(
                                        IOException.class,
                                        () ->
                                                FixtureOrderReader.read(
                                                        root,
                                                        driver,
                                                        "training",
                                                        1002,
                                                        FixtureOrderReader.Column.STATE))
                                .getMessage());
            } finally {
                statement.execute("ROLLBACK");
            }
            assertEquals(
                    "PENDING",
                    FixtureOrderReader.read(
                                    root, driver, "training", 1002, FixtureOrderReader.Column.STATE)
                            .value());
            statement.execute("PRAGMA application_id=0");
            assertEquals(
                    "UNSUPPORTED_FIXTURE",
                    assertThrows(
                                    IOException.class,
                                    () ->
                                            FixtureOrderReader.read(
                                                    root,
                                                    driver,
                                                    "training",
                                                    1001,
                                                    FixtureOrderReader.Column.STATE))
                            .getMessage());
        }
    }

    @Test
    void rejectsMissingAndSymlinkedFixtureFiles() throws Exception {
        var expected = root.resolve(FixtureOrderReader.RELATIVE_FILE);
        assertEquals(
                "MISSING_FIXTURE",
                assertThrows(IOException.class, () -> FixtureOrderReader.readOnlyUrl(root))
                        .getMessage());
        Files.createDirectories(expected.getParent());
        Files.createSymbolicLink(expected, Files.createFile(root.resolve("unbound.sqlite")));
        assertEquals(
                "MISSING_FIXTURE",
                assertThrows(IOException.class, () -> FixtureOrderReader.readOnlyUrl(root))
                        .getMessage());
    }
}
