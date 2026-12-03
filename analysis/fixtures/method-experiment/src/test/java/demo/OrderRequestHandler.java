package demo;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** 单工作线程的合成订单处理器。请求体与响应体均经过实际的 UTF-8 编解码。 */
final class OrderRequestHandler {
    private final Map<String, Integer> prices = new HashMap<>();
    private final Map<String, Integer> discounts = new HashMap<>();
    private final MessageDigest digest;

    OrderRequestHandler() throws NoSuchAlgorithmException {
        digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < 64; i++) prices.put("SKU" + i, 199 + (i * 127) % 6500);
        for (int i = 0; i < 24; i++) discounts.put("C" + i, i % 4 == 0 ? 7 : 0);
    }

    byte[] handle(byte[] body) {
        var fields = new HashMap<String, String>();
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            int cut = pair.indexOf('=');
            fields.put(
                    pair.substring(0, cut),
                    URLDecoder.decode(pair.substring(cut + 1), StandardCharsets.UTF_8));
        }
        int subtotal = 0;
        for (String line : fields.get("items").split(",")) {
            int cut = line.indexOf(':');
            Integer price = prices.get(line.substring(0, cut));
            int quantity = Integer.parseInt(line.substring(cut + 1));
            if (price == null || quantity < 1 || quantity > 12)
                return "{\"error\":\"INVALID_LINE\"}".getBytes(StandardCharsets.UTF_8);
            subtotal += price * quantity;
        }
        int net = subtotal - subtotal * discounts.get(fields.get("customer")) / 100;
        int total = net + (net * 8 + 50) / 100;
        int route =
                switch (fields.get("route")) {
                    case "decline" -> 0;
                    case "approve" -> 1;
                    case "retry" -> 2;
                    default -> throw new IllegalArgumentException("Unexpected fixture route");
                };
        boolean accepted = ReceiptWatch.review(route);
        String order = fields.get("order");
        String receipt = "";
        if (accepted) {
            byte[] key =
                    (order + "|" + fields.get("memo") + "|" + total)
                            .getBytes(StandardCharsets.UTF_8);
            receipt = HexFormat.of().formatHex(digest.digest(key), 0, 8);
        }
        return ("{\"order\":\""
                        + order
                        + "\",\"accepted\":"
                        + accepted
                        + ",\"totalCents\":"
                        + total
                        + ",\"receipt\":\""
                        + receipt
                        + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }
}
