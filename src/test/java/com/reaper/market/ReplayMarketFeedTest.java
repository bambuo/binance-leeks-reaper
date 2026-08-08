package com.reaper.market;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.reaper.TestSupport.bd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 回放行情源：aggTrades 解析与合成盘口 */
class ReplayMarketFeedTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void parsesAggTradesArray() throws Exception {
        String json = """
                [
                  {"a": 1001, "p": "65000.00", "q": "0.10000000", "T": 1700000000000, "m": true},
                  {"a": 1002, "p": "65010.50", "q": "0.05000000", "T": 1700000001000, "m": false}
                ]
                """;
        List<ReplayMarketFeed.AggTrade> trades = ReplayMarketFeed.parseAggTrades(json, MAPPER);
        assertEquals(2, trades.size());
        ReplayMarketFeed.AggTrade first = trades.get(0);
        assertEquals(1001, first.aggId());
        assertEquals(0, bd(65000.00).compareTo(first.price()));
        assertEquals(0, bd(0.1).compareTo(first.qty()));
        assertEquals(1700000000000L, first.timeMs());
    }

    @Test
    void syntheticBookCenteredOnPrice() {
        // spread 0.02% @ 65000 -> half = 6.5, 三档 ±6.5/±13/±19.5
        OrderBook book = ReplayMarketFeed.syntheticBook(bd(65000.00), bd(0.0002));
        assertEquals(3, book.bids().size());
        assertEquals(3, book.asks().size());
        assertEquals(0, bd(64993.50).compareTo(book.bestBid()));
        assertEquals(0, bd(65006.50).compareTo(book.bestAsk()));
        assertEquals(0, bd(64987.00).compareTo(book.bids().get(1).price()));
        // 中价 ≈ 成交价
        assertEquals(0, bd(65000.00).compareTo(book.deepMid().setScale(2, java.math.RoundingMode.HALF_UP)));
    }

    @Test
    void syntheticBookSymmetricSpread() {
        OrderBook book = ReplayMarketFeed.syntheticBook(bd(100.00), bd(0.001));
        // spread = 100 * 0.001 = 0.1 -> bid 99.95 / ask 100.05
        assertEquals(0, bd(99.95).compareTo(book.bestBid()));
        assertEquals(0, bd(100.05).compareTo(book.bestAsk()));
        assertTrue(book.hasTopLevels(3));
    }
}
