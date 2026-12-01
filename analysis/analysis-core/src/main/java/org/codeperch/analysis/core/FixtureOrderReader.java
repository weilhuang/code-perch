package org.codeperch.analysis.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Properties;

/** 每次只读本项目订单夹具的一个允许列，创建独立 SQLite 连接。 */
public final class FixtureOrderReader {
    private static final int APPLICATION_ID = 1129333576;
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    public static final String RELATIVE_FILE = "build/codeperch-fixture/orders.sqlite";

    public enum Column {
        STATE("state"),
        ID("id");
        private final String name;

        Column(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    public record Observation(int order, Column column, String value, Instant observedAt) {}

    private FixtureOrderReader() {}

    public static String readOnlyUrl(Path project) throws IOException {
        try {
            var root = project.toRealPath();
            var file = root.resolve(RELATIVE_FILE);
            if (!Files.isRegularFile(file) || !file.equals(file.toRealPath()))
                throw new IOException("MISSING_FIXTURE");
            if (Files.size(file) > MAX_BYTES) throw new IOException("FIXTURE_LIMIT");
            return "jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro";
        } catch (java.nio.file.NoSuchFileException gone) {
            throw new IOException("MISSING_FIXTURE");
        } catch (AccessDeniedException denied) {
            throw new IOException("DATABASE_PERMISSION");
        }
    }

    public static Observation read(
            Path project, Driver driver, String tenant, int order, Column column)
            throws IOException {
        if (!"training".equals(tenant) || order <= 0 || column == null)
            throw new IOException("ROW_SCOPE_DENIED");
        try {
            var url = readOnlyUrl(project);
            try (var connection = driver.connect(url, new Properties())) {
                if (connection == null) throw new IOException("DATABASE_UNAVAILABLE");
                checkSource(connection);
                try (var select =
                        connection.prepareStatement(
                                "SELECT "
                                        + column.name
                                        + " FROM main.orders WHERE tenant=? AND id=? LIMIT 2")) {
                    select.setString(1, tenant);
                    select.setInt(2, order);
                    try (var result = select.executeQuery()) {
                        var time = Instant.now();
                        if (!result.next()) return new Observation(order, column, null, time);
                        var value = result.getString(1);
                        if ((column == Column.STATE
                                        && !("PAID".equals(value) || "PENDING".equals(value)))
                                || (column == Column.ID && !Integer.toString(order).equals(value))
                                || result.next()) throw new IOException("UNSUPPORTED_FIXTURE");
                        return new Observation(order, column, value, time);
                    }
                }
            }
        } catch (AccessDeniedException denied) {
            throw new IOException("DATABASE_PERMISSION");
        } catch (SQLException failure) {
            // 异常文本可能含目录、参数或驱动配置，只传递固定状态。
            throw new IOException(
                    switch (failure.getErrorCode() & 255) {
                        case 5, 6, 9 -> "DATABASE_TIMEOUT";
                        case 3, 8, 14, 23 -> "DATABASE_PERMISSION";
                        default -> "DATABASE_UNAVAILABLE";
                    });
        }
    }

    private static void checkSource(Connection connection) throws SQLException, IOException {
        try (var command = connection.createStatement()) {
            command.execute("PRAGMA busy_timeout=300");
            command.execute("PRAGMA query_only=ON");
            command.execute("PRAGMA trusted_schema=OFF");
            try (var marker = command.executeQuery("PRAGMA main.application_id")) {
                if (!marker.next() || marker.getInt(1) != APPLICATION_ID)
                    throw new IOException("UNSUPPORTED_FIXTURE");
            }
            try (var table = command.executeQuery("PRAGMA main.table_list('orders')")) {
                if (!table.next() || !"table".equals(table.getString("type")) || table.next())
                    throw new IOException("UNSUPPORTED_FIXTURE");
            }
            try (var columns = command.executeQuery("PRAGMA main.table_info('orders')")) {
                boolean tenant = false, key = false, state = false;
                while (columns.next()) {
                    String name = columns.getString("name");
                    String type = columns.getString("type");
                    int pk = columns.getInt("pk");
                    if ("tenant".equals(name)) tenant = "TEXT".equalsIgnoreCase(type) && pk == 1;
                    else if ("id".equals(name)) key = "INTEGER".equalsIgnoreCase(type) && pk == 2;
                    else if ("state".equals(name)) state = "TEXT".equalsIgnoreCase(type) && pk == 0;
                    else if (pk != 0) throw new IOException("UNSUPPORTED_FIXTURE");
                }
                if (!tenant || !key || !state) throw new IOException("UNSUPPORTED_FIXTURE");
            }
        }
    }
}
