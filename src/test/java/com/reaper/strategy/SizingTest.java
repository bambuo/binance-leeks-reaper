package com.reaper.strategy;

import java.math.BigDecimal;

import com.reaper.TestConfigs;
import com.reaper.market.SymbolSpec;
import org.junit.jupiter.api.Test;

import static com.reaper.TestSupport.bd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 下单量换算：数量 = quote 资产 × 比例 / 价格，与账户规模解耦。
 * 核心场景：初始金额 100 或 100000 USDT 都按同一套比例参数跑。
 */
class SizingTest {

    @Test
    void initialBaseIsQuoteOverPriceAtTarget50() {
        // target 0.5: base = quote × 0.5/(1-0.5) / price = quote/price
        BigDecimal base = Sizing.initialBase(TestConfigs.defaultProps(), bd(1213.35));
        assertEquals(0, bd(10000).divide(bd(1213.35), 8, java.math.RoundingMode.HALF_UP).compareTo(base));
    }

    @Test
    void quantitiesScaleWithAccountSize() {
        // 10000 USDT 账户 @100: 平衡小单 6.0, 上限 60, 最小 1.0, 每轮扣除 0.05
        BigDecimal orderSize = Sizing.orderSize(TestConfigs.defaultProps(), bd(10000), bd(100));
        BigDecimal maxTrade = Sizing.maxTradeAmount(TestConfigs.defaultProps(), bd(10000), bd(100));
        BigDecimal minTrade = Sizing.minTradeAmount(TestConfigs.defaultProps(), bd(10000), bd(100));
        BigDecimal penalty = Sizing.roundPenalty(TestConfigs.defaultProps(), bd(10000), bd(100));
        assertEquals(0, bd(6.0).compareTo(orderSize));
        assertEquals(0, bd(60).compareTo(maxTrade));
        assertEquals(0, bd(1.0).compareTo(minTrade));
        assertEquals(0, bd(0.05).compareTo(penalty));

        // 100 USDT 小账户 @100: 全部同比例缩小 100 倍 —— 小账户跑得动
        BigDecimal smallOrder = Sizing.orderSize(TestConfigs.defaultProps(), bd(100), bd(100));
        BigDecimal smallMax = Sizing.maxTradeAmount(TestConfigs.defaultProps(), bd(100), bd(100));
        BigDecimal smallMin = Sizing.minTradeAmount(TestConfigs.defaultProps(), bd(100), bd(100));
        assertEquals(0, bd(0.06).compareTo(smallOrder));
        assertEquals(0, bd(0.6).compareTo(smallMax));
        assertEquals(0, bd(0.01).compareTo(smallMin));
        // 上限 >= 最小（小账户下仍有交易空间）
        assertTrue(smallMax.compareTo(smallMin) >= 0);
    }

    @Test
    void volumeThresholdIsQuotePerPrice() {
        // 30000 quote / 100 = 300 base
        assertEquals(0, bd(300).compareTo(Sizing.volumeThreshold(TestConfigs.defaultProps(), bd(100))));
    }

    /** 10 USDT 小账户 + 交易所规格：比例换算低于 LOT_SIZE 时抬升到 minQty 并对齐 */
    @Test
    void minTradeLiftedToExchangeLotSizeForTinyAccount() {
        SymbolSpec spec = new SymbolSpec(bd(0.0001), bd(0.0001), bd(0.01));
        try {
            Sizing.setSpec(spec);
            // 10 USDT @ 1213: 比例值 10*0.01/1213 ≈ 0.00008 < LOT_SIZE 0.0001 -> 抬升到 0.0001
            assertEquals(0, bd(0.0001).compareTo(
                    Sizing.minTradeAmount(TestConfigs.defaultProps(), bd(10), bd(1213.35))));
            // 平衡小单 10*0.06/1213 ≈ 0.00049 -> 向下对齐 0.0004
            assertEquals(0, bd(0.0004).compareTo(
                    Sizing.orderSize(TestConfigs.defaultProps(), bd(10), bd(1213.35))));
            // 上限 10*0.6/1213 ≈ 0.0049 -> 0.0049
            assertEquals(0, bd(0.0049).compareTo(
                    Sizing.maxTradeAmount(TestConfigs.defaultProps(), bd(10), bd(1213.35))));
        } finally {
            Sizing.setSpec(null);
        }
    }

    /** 规格注入后 minTrade 不低于 LOT_SIZE，上限 >= 最小量（小账户仍有交易空间） */
    @Test
    void smallAccountKeepsTradingHeadroom() {
        SymbolSpec spec = new SymbolSpec(bd(0.0001), bd(0.0001), bd(0.01));
        try {
            Sizing.setSpec(spec);
            BigDecimal min = Sizing.minTradeAmount(TestConfigs.defaultProps(), bd(10), bd(1213.35));
            BigDecimal max = Sizing.maxTradeAmount(TestConfigs.defaultProps(), bd(10), bd(1213.35));
            assertEquals(0, bd(0.0001).compareTo(min));
            assertEquals(0, max.compareTo(min.max(max)));  // max >= min
        } finally {
            Sizing.setSpec(null);
        }
    }
}
