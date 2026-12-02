package demo;

import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.support.GenericApplicationContext;

/** 用户从 IDEA 运行这个订单夹具。所有调用都由编译期的签名确定。 */
public final class ReceiptRoutes {
    public interface BoxedRule {
        boolean shouldRecord(Integer rows);
    }

    private final ReceiptVariants existing;
    private final BoxedRule bean;
    private final AtomicInteger orders = new AtomicInteger();

    ReceiptRoutes(ReceiptVariants existing, BoxedRule bean) {
        this.existing = existing;
        this.bean = bean;
    }

    public static void main(String[] args) throws Exception {
        var existing = new ReceiptVariants(1);
        var observations = new AtomicInteger();
        try (var context = new GenericApplicationContext()) {
            context.registerBean(
                    "receiptRule", BoxedRule.class, () -> countedBean(existing, observations));
            context.refresh();
            var routes =
                    new ReceiptRoutes(existing, context.getBean("receiptRule", BoxedRule.class));
            ReceiptExperiment.console(
                    args,
                    ReceiptRoutes.class,
                    "Choose route and rows / 选择入口和行数  static | bean | long | order | direct  0/1/2",
                    routes::choose);
            System.out.println(
                    "Order entries / 订单入口 "
                            + routes.orders.get()
                            + " · proxy observations / 代理观测 "
                            + observations.get());
        }
    }

    private static BoxedRule countedBean(ReceiptVariants existing, AtomicInteger observations) {
        var factory = new ProxyFactory(existing);
        factory.addAdvice(
                (MethodInterceptor)
                        invocation -> {
                            observations.incrementAndGet();
                            return invocation.proceed();
                        });
        return (BoxedRule) factory.getProxy();
    }

    private ReceiptExperiment.Choice choose(String command) {
        int space = command.indexOf(' ');
        if (space <= 0 || command.length() != space + 2) return null;
        int rows = command.charAt(space + 1) - '0';
        if (rows < 0 || rows > 2) return null;
        return switch (command.substring(0, space)) {
            case "static" ->
                    new ReceiptExperiment.Choice(
                            ReceiptExperiment.Route.STATIC_INT,
                            rows,
                            () -> ReceiptVariants.shouldRecord(rows));
            case "bean" ->
                    new ReceiptExperiment.Choice(
                            ReceiptExperiment.Route.BEAN_BOXED,
                            rows,
                            () -> bean.shouldRecord(Integer.valueOf(rows)));
            case "long" ->
                    new ReceiptExperiment.Choice(
                            ReceiptExperiment.Route.INSTANCE_LONG,
                            rows,
                            () -> existing.shouldRecord((long) rows));
            case "order" ->
                    new ReceiptExperiment.Choice(
                            ReceiptExperiment.Route.ORDER_ENTRY, rows, () -> receiveOrder(rows));
            case "direct" ->
                    new ReceiptExperiment.Choice(
                            ReceiptExperiment.Route.INSTANCE_BOXED,
                            rows,
                            () -> existing.shouldRecord(Integer.valueOf(rows)));
            default -> null;
        };
    }

    // 自建业务入口将同一订单的重复回执归为一条，再交给 Spring Bean。
    private boolean receiveOrder(int rows) {
        orders.incrementAndGet();
        return bean.shouldRecord(Integer.valueOf(Math.min(rows, 1)));
    }
}
