package com.reaper.exchange;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** GET /api/v3/account/commission 响应解析：实际费率 = standard + special + tax */
class BinanceExchangeTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void sumsStandardSpecialAndTax() {
        // standard 0.001 (0.1%) + special 0.0001 + tax 0.00001 -> maker 0.00111
        String json = """
                {
                  "symbol": "BTCUSDT",
                  "standardCommission": {"maker": "0.00100000", "taker": "0.00100000"},
                  "specialCommission":  {"maker": "0.00010000", "taker": "0.00020000"},
                  "taxCommission":      {"maker": "0.00001000", "taker": "0.00002000"},
                  "discount": {"enabledForAccount": true, "enabledForSymbol": true,
                               "discountAsset": "BNB", "discount": "0.75000000"}
                }
                """;
        BinanceExchange.CommissionRates rates = BinanceExchange.parseCommissionRates(json, MAPPER);
        assertEquals(0, new BigDecimal("0.00111000").compareTo(rates.maker()));
        assertEquals(0, new BigDecimal("0.00122000").compareTo(rates.taker()));
    }

    @Test
    void handlesMissingGroupsAsZero() {
        String json = """
                {
                  "symbol": "BTCUSDT",
                  "standardCommission": {"maker": "0.00075000", "taker": "0.00075000"}
                }
                """;
        BinanceExchange.CommissionRates rates = BinanceExchange.parseCommissionRates(json, MAPPER);
        // 只含 standard（BNB 折扣后的 VIP 费率场景）
        assertEquals(0, new BigDecimal("0.00075000").compareTo(rates.maker()));
        assertEquals(0, new BigDecimal("0.00075000").compareTo(rates.taker()));
    }

    @Test
    void rejectsMalformedJson() {
        assertThrows(IllegalStateException.class,
                () -> BinanceExchange.parseCommissionRates("{not json", MAPPER));
    }
}
