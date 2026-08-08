package com.reaper.market;

import java.math.BigDecimal;
import java.util.Map;

import com.binance.connector.client.impl.SpotClientImpl;
import com.binance.connector.client.enums.DefaultUrls;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 交易对规格：启动时从公开 GET /api/v3/exchangeInfo 拉取
 * LOT_SIZE（minQty/stepSize）与 PRICE_FILTER（tickSize），
 * 供 Sizing 把下单量抬升/对齐到交易所允许的精度——
 * 小账户（如 10 USDT）按比例换算出的数量可能低于交易所最小量，实盘会被拒绝。
 */
public record SymbolSpec(BigDecimal minQty, BigDecimal stepSize, BigDecimal tickSize) {

    /** 拉取失败返回 null（调用方回退为不保护） */
    public static SymbolSpec fetch(ObjectMapper mapper, String symbol) {
        try {
            String json = new SpotClientImpl(DefaultUrls.PROD_URL).createMarket()
                    .exchangeInfo(Map.of("symbol", symbol));
            JsonNode node = mapper.readTree(json).get("symbols").get(0);
            BigDecimal minQty = null;
            BigDecimal stepSize = null;
            BigDecimal tickSize = null;
            for (JsonNode filter : node.get("filters")) {
                String type = filter.get("filterType").asString();
                if ("LOT_SIZE".equals(type)) {
                    minQty = new BigDecimal(filter.get("minQty").asString());
                    stepSize = new BigDecimal(filter.get("stepSize").asString());
                } else if ("PRICE_FILTER".equals(type)) {
                    tickSize = new BigDecimal(filter.get("tickSize").asString());
                }
            }
            if (minQty == null || tickSize == null) {
                return null;
            }
            return new SymbolSpec(minQty, stepSize, tickSize);
        } catch (Exception e) {
            return null;
        }
    }

    /** 向上对齐到 stepSize 整数倍（确保数量 >= 指定值且满足精度） */
    public BigDecimal ceilToStep(BigDecimal qty) {
        return qty.divide(stepSize, 0, java.math.RoundingMode.CEILING).multiply(stepSize);
    }

    /** 向下对齐到 stepSize 整数倍（确保数量 <= 指定值且满足精度） */
    public BigDecimal floorToStep(BigDecimal qty) {
        return qty.divide(stepSize, 0, java.math.RoundingMode.FLOOR).multiply(stepSize);
    }

    /** 价格对齐到 tickSize 整数倍（HALF_UP） */
    public BigDecimal alignPrice(BigDecimal price) {
        return price.divide(tickSize, 0, java.math.RoundingMode.HALF_UP).multiply(tickSize);
    }
}
