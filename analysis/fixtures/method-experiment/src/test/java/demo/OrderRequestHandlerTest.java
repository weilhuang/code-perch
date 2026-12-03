package demo;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OrderRequestHandlerTest {
    @Test
    void pricesEncodedOrdersAndReturnsOnlyAnAcceptedReceipt() throws Exception {
        var handler = new OrderRequestHandler();
        String form =
                "order=O1&customer=C0&items=SKU0%3A2%2CSKU1%3A3&memo=%E7%AD%BE%E6%94%B6+%2B&route=";
        String approved =
                "{\"order\":\"O1\",\"accepted\":true,\"totalCents\":1382,\"receipt\":\"cf6be2f8412b4dc0\"}";
        for (String route : new String[] {"approve", "retry"}) {
            assertEquals(
                    approved, new String(handler.handle((form + route).getBytes(UTF_8)), UTF_8));
        }
        assertEquals(
                "{\"order\":\"O1\",\"accepted\":false,\"totalCents\":1382,\"receipt\":\"\"}",
                new String(handler.handle((form + "decline").getBytes(UTF_8)), UTF_8));
        assertEquals(
                "{\"error\":\"INVALID_LINE\"}",
                new String(
                        handler.handle((form.replace("SKU1", "SKU99") + "approve").getBytes(UTF_8)),
                        UTF_8));
    }
}
