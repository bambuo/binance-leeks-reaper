package com.reaper.exchange;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.binance.connector.client.impl.SpotClientImpl;
import com.binance.connector.client.impl.spot.Trade;
import com.binance.connector.client.enums.DefaultUrls;
import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.AccountInfo;
import com.reaper.exchange.Exchange.OpenOrder;
import com.reaper.exchange.Exchange.OrderResult;
import com.reaper.exchange.Exchange.OrderStatus;
import com.reaper.exchange.Exchange.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 实盘交易所：Binance 现货 REST（官方连接器，HMAC 签名）。
 * 仅构造 trade 模块：下单/撤单/查单/查账户/查未完成订单。
 */
public final class BinanceExchange implements Exchange {

    private static final Logger log = LoggerFactory.getLogger(BinanceExchange.class);

    private final ObjectMapper mapper;
    private final String symbol;
    private final String baseAsset;
    private final String quoteAsset;
    private final Trade trade;
    private final long recvWindowMs = 5000;

    /** 实际手续费率（含 VIP 等级与 BNB 折扣后的最终值） */
    public record CommissionRates(BigDecimal maker, BigDecimal taker) {
    }

    public BinanceExchange(ObjectMapper mapper, ReaperProperties props) {
        this.mapper = mapper;
        this.symbol = props.symbol();
        this.baseAsset = props.baseAsset();
        this.quoteAsset = props.quoteAsset();
        ReaperProperties.Account account = props.account();
        SpotClientImpl client = new SpotClientImpl(account.apiKey(), account.apiSecret(), DefaultUrls.PROD_URL);
        this.trade = client.createTrade();
    }

    /**
     * GET /api/v3/account/commission (weight 20)：
     * 返回账户对当前 symbol 的实际费率，已包含 VIP 等级与 BNB 折扣。
     * 单位为小数比率（"0.00100000" = 0.1%），与配置语义一致。
     */
    public CommissionRates fetchCommissionRates() {
        String json = trade.commission(Map.of(
                "symbol", symbol,
                "timestamp", now(),
                "recvWindow", recvWindowMs));
        return parseCommissionRates(json, mapper);
    }

    /**
     * 解析费率响应：实际费率 = standard + special + tax。
     * （接口返回的 standardCommission 已是 BNB 折扣后的最终值；
     *  specialCommission 为账户级附加费率，taxCommission 为税费。）
     */
    static CommissionRates parseCommissionRates(String json, ObjectMapper mapper) {
        JsonNode node;
        try {
            node = mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("failed to parse commission response: " + json, e);
        }
        return new CommissionRates(
                rate(node, "maker"),
                rate(node, "taker"));
    }

    private static BigDecimal rate(JsonNode node, String key) {
        BigDecimal total = BigDecimal.ZERO;
        for (String group : new String[]{"standardCommission", "specialCommission", "taxCommission"}) {
            JsonNode g = node.get(group);
            if (g != null && g.has(key)) {
                total = total.add(new BigDecimal(g.get(key).asString()));
            }
        }
        return total;
    }

    @Override
    public String name() {
        return "binance-live";
    }

    @Override
    public AccountInfo fetchAccount() {
        String json = trade.account(Map.of("timestamp", now(), "recvWindow", recvWindowMs));
        JsonNode balances;
        try {
            balances = mapper.readTree(json).get("balances");
        } catch (Exception e) {
            throw new IllegalStateException("failed to parse account response: " + json, e);
        }
        BigDecimal base = BigDecimal.ZERO;
        BigDecimal quote = BigDecimal.ZERO;
        for (JsonNode b : balances) {
            String asset = b.get("asset").asString();
            BigDecimal free = new BigDecimal(b.get("free").asString());
            if (baseAsset.equals(asset)) {
                base = free;
            } else if (quoteAsset.equals(asset)) {
                quote = free;
            }
        }
        return new AccountInfo(base, quote);
    }

    @Override
    public OrderResult placeLimit(Side side, BigDecimal price, BigDecimal qty) {
        String json = trade.newOrder(Map.of(
                "symbol", symbol,
                "side", side.name(),
                "type", "LIMIT",
                "timeInForce", "GTC",
                "quantity", qty.stripTrailingZeros().toPlainString(),
                "price", price.stripTrailingZeros().toPlainString(),
                "timestamp", now(),
                "recvWindow", recvWindowMs));
        JsonNode node = parse(json);
        return result(node);
    }

    @Override
    public OrderResult cancel(String orderId) {
        String json = trade.cancelOrder(Map.of(
                "symbol", symbol,
                "orderId", orderId,
                "timestamp", now(),
                "recvWindow", recvWindowMs));
        return result(parse(json));
    }

    @Override
    public OrderResult fetchOrder(String orderId) {
        String json = trade.getOrder(Map.of(
                "symbol", symbol,
                "orderId", orderId,
                "timestamp", now(),
                "recvWindow", recvWindowMs));
        return result(parse(json));
    }

    @Override
    public List<OpenOrder> openOrders() {
        String json = trade.getOpenOrders(Map.of(
                "symbol", symbol,
                "timestamp", now(),
                "recvWindow", recvWindowMs));
        JsonNode array = parse(json);
        List<OpenOrder> orders = new ArrayList<>();
        for (JsonNode o : array) {
            orders.add(new OpenOrder(o.get("orderId").asString(), o.get("time").asLong()));
        }
        return orders;
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("failed to parse response: " + json, e);
        }
    }

    private OrderResult result(JsonNode node) {
        String status = node.get("status").asString();
        BigDecimal executed = node.has("executedQty")
                ? new BigDecimal(node.get("executedQty").asString())
                : BigDecimal.ZERO;
        return new OrderResult(node.get("orderId").asString(), mapStatus(status), executed);
    }

    private static OrderStatus mapStatus(String status) {
        return switch (status) {
            case "NEW" -> OrderStatus.NEW;
            case "PARTIALLY_FILLED" -> OrderStatus.PARTIALLY_FILLED;
            case "FILLED" -> OrderStatus.FILLED;
            case "CANCELED", "EXPIRED" -> OrderStatus.CANCELLED;
            case "PENDING_CANCEL" -> OrderStatus.PENDING_CANCEL;
            default -> {
                log.warn("unknown order status: {}", status);
                yield OrderStatus.UNKNOWN;
            }
        };
    }

    private static String now() {
        return String.valueOf(System.currentTimeMillis());
    }
}
