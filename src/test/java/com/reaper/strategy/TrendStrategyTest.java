package com.reaper.strategy;

import java.math.BigDecimal;

import com.reaper.TestConfigs;
import com.reaper.TestSupport;
import com.reaper.exchange.Exchange.AccountInfo;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.OrderBook;
import com.reaper.market.PriceSeries;
import org.junit.jupiter.api.Test;

import static com.reaper.TestSupport.book;
import static com.reaper.TestSupport.bd;
import static com.reaper.TestSupport.series;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 趋势触发条件测试，对照原版 trading_okcoin.groovy:183-196：
 *   A: p[-1] - max(p[-6..-2]) > burst              -> 突破前 5 tick 最高价
 *   B: p[-1] - max(p[-6..-3]) > burst && p[-1] > p[-2]  -> 剔除前 tick 后创新高 + 跟涨确认
 *   bull = numTick>2 && (A || (B && C))
 */
class TrendStrategyTest {

    private static final AccountInfo ACCOUNT = new AccountInfo(bd(0.1), bd(5000));
    private static final OrderBook BOOK = book(100.00, 100.10);

    /** 14 个 100.00 后一个 100.50：p[-1] 突破 p[-6..-2] 的最高价 100 */
    @Test
    void bullOnNewHighBreakout() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[14] = 100.50;
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertTrue(signal.triggered());
        assertEquals(Side.BUY, signal.side());
        // amount = 5000 / quoteBid * 0.99
        BigDecimal bid = BOOK.quoteBid(TestConfigs.defaultProps().order().quoteSkew(),
                TestConfigs.defaultProps().order().quoteOffsetQuote());
        assertEquals(bd(5000).divide(bid, 8, java.math.RoundingMode.HALF_UP).multiply(bd(0.99)), signal.amount());
    }

    /** 前一 tick 已是高点（条件 A 失败），但剔除它仍创新高且最后一根上涨 -> 条件 B&&C 触发 */
    @Test
    void bullOnFollowThroughAfterPreviousHigh() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[13] = 100.50;  // p[-2] 已创新高
        prices[14] = 100.60;  // p[-1] 继续上涨
        PriceSeries ps = series(prices);

        // 条件 A 检查：p[-1] - max(p[-6..-2]) = 100.60 - 100.50 = 0.10 < burst(100.60*0.003≈0.302) -> A 失败
        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertTrue(signal.triggered(), "B&&C 分支应触发");
        assertEquals(Side.BUY, signal.side());
    }

    /** 前一 tick 创新高但最后一根下跌 -> 条件 C 失败，不触发 */
    @Test
    void noBullWhenLastTickFallsBack() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[13] = 100.50;
        prices[14] = 100.40;  // 回落
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertFalse(signal.triggered());
    }

    /** 对称做空：跌破前 5 tick 最低价 */
    @Test
    void bearOnNewLowBreakout() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[14] = 99.50;
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertTrue(signal.triggered());
        assertEquals(Side.SELL, signal.side());
        assertEquals(bd(0.1), signal.amount());  // 卖出全部 free BTC
    }

    /** 波动不足不触发 */
    @Test
    void noSignalBelowBurstThreshold() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[14] = 100.10;  // 0.1 < burst 0.3
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertFalse(signal.triggered());
    }

    /** numTick 冷却：距上次交易不足 3 tick 不触发 */
    @Test
    void noSignalDuringCooldown() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[14] = 100.50;
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 2);

        assertFalse(signal.triggered());
    }

    /** 可用余额为零不触发 */
    @Test
    void noSignalWithEmptyAccount() {
        double[] prices = new double[15];
        java.util.Arrays.fill(prices, 100.00);
        prices[14] = 100.50;
        PriceSeries ps = series(prices);

        var signal = TrendStrategy.evaluate(ps, BOOK, new AccountInfo(bd(0), bd(0)),
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);

        assertFalse(signal.triggered());
    }

    /** 价格序列未满 15 tick（预热期）不触发 */
    @Test
    void noSignalBeforeWarmup() {
        PriceSeries ps = series(100.00, 100.50);  // 只有 2 个 tick
        var signal = TrendStrategy.evaluate(ps, BOOK, ACCOUNT,
                TestConfigs.defaultProps().trend(), TestConfigs.defaultProps().order(), 10);
        assertFalse(signal.triggered());
    }
}
