package demo.tx;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 只在新建目录创建订单库。Mapper、应用写连接和独立只读连接均限于这个夹具。 */
public final class OrderTransactions {
    public interface Orders {
        @Update(
                "UPDATE orders SET state='PAID' WHERE tenant=#{tenant} AND id=#{id} AND state='PENDING'")
        int pay(@Param("tenant") String tenant, @Param("id") int id);

        @Select("SELECT state FROM orders WHERE tenant=#{tenant} AND id=#{id}")
        String state(@Param("tenant") String tenant, @Param("id") int id);
    }

    @Name("demo.CodePerchFixtureTransaction")
    static final class TransactionFact extends Event {
        int protocol;
        String transactionId;
        String scopeId;
        String connectionId;
        String leaseId;
        String phase;
        int rows;
        String state;
        String boundary;
        int batchSlot;
    }

    public record Fact(
            String transactionId, String scopeId, String phase, int rows, String state) {}

    public record Result(
            List<Fact> facts, List<String> completions, int isolation, String otherTenantState) {}

    private static final class BeforeCommit extends RuntimeException {}

    private final Path database;
    private final SingleConnectionDataSource writer;

    public record Borrow(String connectionId, String leaseId) {}

    private final Borrow borrow;
    private final Runnable beforeUpdate;
    private final Connection target;
    private final Orders mapper;
    private final TransactionTemplate template;
    private final List<Fact> facts = new ArrayList<>();
    private final List<String> completions = new ArrayList<>();

    OrderTransactions(Path file, Connection connection, Borrow borrow, Runnable beforeUpdate)
            throws Exception {
        this.borrow = borrow;
        this.beforeUpdate = beforeUpdate;
        database = file;
        target = connection;
        writer = new SingleConnectionDataSource(target, true);
        template = new TransactionTemplate(new DataSourceTransactionManager(writer));
        mapper = sessions(writer, ExecutorType.SIMPLE).getMapper(Orders.class);
    }

    static SqlSessionTemplate sessions(DataSource writer, ExecutorType executorType)
            throws Exception {
        var factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(writer);
        factoryBean.setTransactionFactory(new SpringManagedTransactionFactory());
        var factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(Orders.class);
        return new SqlSessionTemplate(factory, executorType);
    }

    private void fact(String tx, String scope, String phase, int rows, String state) {
        facts.add(new Fact(tx, scope, phase, rows, state));
        var event = new TransactionFact();
        event.protocol = borrow == null ? 1 : 2;
        if (borrow != null) {
            event.connectionId = borrow.connectionId();
            event.leaseId = borrow.leaseId();
        }
        event.transactionId = tx;
        event.scopeId = scope;
        event.phase = phase;
        event.rows = rows;
        event.state = state;
        event.commit();
    }

    private String independent(String tenant, int id) {
        return independent(database, tenant, id);
    }

    static String independent(Path database, String tenant, int id) {
        try (var observer =
                DriverManager.getConnection(
                        "jdbc:sqlite:" + database.toUri().toASCIIString() + "?mode=ro")) {
            return state(observer, tenant, id);
        } catch (SQLException failed) {
            throw new IllegalStateException("FIXTURE_READ_FAILED", failed);
        }
    }

    static String state(Connection reader, String tenant, int id) throws SQLException {
        try (var query =
                reader.prepareStatement("SELECT state FROM orders WHERE tenant=? AND id=?")) {
            query.setString(1, tenant);
            query.setInt(2, id);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("MISSING_FIXTURE_ROW");
                return rows.getString(1);
            }
        }
    }

    String attempt(String tenant, int order, String scope, boolean fail, boolean emitCompletion) {
        var tx = UUID.randomUUID().toString();
        try {
            template.executeWithoutResult(
                    status -> {
                        var bound = DataSourceUtils.getConnection(writer);
                        try {
                            if (!TransactionSynchronizationManager.isActualTransactionActive()
                                    || !DataSourceUtils.isConnectionTransactional(bound, writer)
                                    || DataSourceUtils.getTargetConnection(bound) != target)
                                throw new IllegalStateException("FIXTURE_CONNECTION_CHANGED");
                            TransactionSynchronizationManager.registerSynchronization(
                                    new TransactionSynchronization() {
                                        @Override
                                        public void afterCompletion(int code) {
                                            String phase =
                                                    switch (code) {
                                                        case STATUS_COMMITTED -> "COMMITTED";
                                                        case STATUS_ROLLED_BACK -> "ROLLED_BACK";
                                                        default -> "COMPLETION_UNKNOWN";
                                                    };
                                            completions.add(phase);
                                            if (emitCompletion) fact(tx, scope, phase, -1, "");
                                        }
                                    });
                            if (borrow != null) fact(tx, scope, "ACTIVE_BORROW", -1, "");
                            beforeUpdate.run();
                            fact(tx, scope, "MAPPER_UPDATE", mapper.pay(tenant, order), "");
                            fact(tx, scope, "APPLICATION_READ", -1, mapper.state(tenant, order));
                            fact(tx, scope, "INDEPENDENT_BEFORE", -1, independent(tenant, order));
                            if (fail) throw new BeforeCommit();
                        } finally {
                            DataSourceUtils.releaseConnection(bound, writer);
                        }
                    });
        } catch (BeforeCommit expected) {
            if (!fail) throw expected;
        }
        fact(tx, scope, "INDEPENDENT_AFTER", -1, independent(tenant, order));
        return tx;
    }

    static void initialize(java.sql.Statement setup) throws SQLException {
        setup.execute("PRAGMA application_id=1129333576");
        setup.execute(
                "CREATE TABLE orders(tenant TEXT NOT NULL,id INTEGER NOT NULL,state TEXT NOT NULL,PRIMARY KEY(tenant,id))");
        setup.execute(
                "INSERT INTO orders VALUES ('training',1001,'PENDING'),('training',1002,'PENDING'),('other',1001,'PENDING')");
    }

    public static Result run(Path newDirectory, boolean emitCompletion) throws Exception {
        var directory = Files.createDirectory(newDirectory).toRealPath();
        var file = Files.createFile(directory.resolve("orders.sqlite"));
        try (var app =
                        DriverManager.getConnection(
                                "jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=rw");
                var setup = app.createStatement();
                var recording = new Recording()) {
            initialize(setup);
            var fixture = new OrderTransactions(file, app, null, () -> {});
            recording.enable(TransactionFact.class).withoutStackTrace();
            recording.start();
            String firstScope = UUID.randomUUID().toString();
            fixture.attempt("training", 1001, firstScope, false, emitCompletion);
            fixture.attempt("training", 1001, firstScope, false, emitCompletion);
            fixture.attempt("training", 1002, UUID.randomUUID().toString(), true, emitCompletion);
            recording.stop();
            recording.dump(directory.resolve("transactions.jfr"));
            return new Result(
                    List.copyOf(fixture.facts),
                    List.copyOf(fixture.completions),
                    app.getTransactionIsolation(),
                    fixture.independent("other", 1001));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 && !(args.length == 2 && args[1].equals("--omit-completion")))
            throw new IllegalArgumentException(
                    "Expected a new fixture directory and an optional --omit-completion");
        var result = run(Path.of(args[0]), args.length == 1);
        System.out.println(
                "completionCallbacks="
                        + result.completions()
                        + " isolation="
                        + result.isolation()
                        + " otherTenant="
                        + result.otherTenantState());
    }
}
