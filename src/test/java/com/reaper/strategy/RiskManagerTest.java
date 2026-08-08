package com.reaper.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.reaper.TestConfigs;
import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.PriceSeries;
import org.junit.jupiter.api.Test;

import static com.reaper.TestSupport.book;
import static com.reaper.TestSupport.bd;
import static com.reaper.TestSupport.series;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 9 重阻尼 + 手续费守卫 + 价差守卫 + 仓位守卫 + 上下限（数量按账户 quote 比例换算） */
class RiskManagerTest {

    private static final BigDecimal BURST = bd(0.3);  // 100 * 0.003
    private static final BigDecimal VOL_HIGH = bd(1000);  // >= 阈值 30000/100=300, 不触发 vol 阻尼
    private static final TrendStrategy.Signal SIGNAL =
            new TrendStrategy.Signal(Side.BUY, bd(1.0), true, BURST);

    private static ReaperProperties props() {
        return TestConfigs.defaultProps();
    }

    @Test
    void volumeBelowThresholdScalesProportionally() {
        // 阈值 = 30000 quote / 100 price = 300 base; vol=0.25 -> x(0.25/300)
        BigDecimal amount = RiskManager.dampen(SIGNAL, series(100, 100, 100, 100, 100, 100),
                book(100.00, 100.10), bd(0.25), 100, props());
        BigDecimal expected = bd(1.0).multiply(bd(0.25).divide(bd(300), 8, RoundingMode.HALF_UP));
        assertEquals(0, expected.compareTo(amount));
    }

    @Test
    void cooldownTicksDampenTwice() {
        // numTick=4 <5 -> x0.8; <10 -> x0.8 => 0.64（vol 高于阈值不缩减）
        BigDecimal amount = RiskManager.dampen(SIGNAL, series(100, 100, 100, 100, 100, 100),
                book(100.00, 100.10), VOL_HIGH, 4, props());
        assertEquals(0, bd(0.64).compareTo(amount));
    }

    @Test
    void priceNotAtHighDampensBuy() {
        // 窗口内最高价 = 最新价本身 -> 不衰减；把最高价放在前面 -> x0.9
        PriceSeries peaked = series(101, 100, 100, 100, 100, 100);
        BigDecimal amount = RiskManager.dampen(SIGNAL, peaked, book(100.00, 100.10), VOL_HIGH, 100, props());
        assertEquals(0, bd(0.9).compareTo(amount));
    }

    @Test
    void priceAtHighDoesNotDampen() {
        // 最新价 = 窗口最高价 -> 不动量回落, 不衰减
        PriceSeries rising = series(99, 100, 100, 100, 100, 100);
        BigDecimal amount = RiskManager.dampen(SIGNAL, rising, book(100.00, 100.10), VOL_HIGH, 100, props());
        assertEquals(0, bd(1.0).compareTo(amount));
    }

    @Test
    void largeTickMoveDampensThreeTimes() {
        // 单 tick 波动 1.5 > 4*burst(1.2) -> x0.9^3
        BigDecimal amount = RiskManager.dampen(SIGNAL, series(100, 100, 100, 100, 100, 101.5),
                book(100.00, 100.10), VOL_HIGH, 100, props());
        assertEquals(0, bd(0.729).compareTo(amount));
    }

    @Test
    void wideSpreadDampens() {
        // spread 1.3 > 4*burst(1.2) -> x0.9^3（价差以 burst 的绝对值为单位比较）
        BigDecimal amount = RiskManager.dampen(SIGNAL, series(100, 100, 100, 100, 100, 100),
                book(99.35, 100.65), VOL_HIGH, 100, props());
        assertEquals(0, bd(0.729).compareTo(amount));
    }

    @Test
    void feeGuardBlocksWhenBurstBelowRoundTripFees() {
        // 默认 burst 0.3% >= (0.1%+0.1%)*1.2=0.24% -> 通过
        assertTrue(RiskManager.feeGuardPasses(props().trend(), props().fees()));
        // 把 burst 降到 0.2% < 0.24% -> 拦截
        ReaperProperties lowBurst = new ReaperProperties(
                props().mode(), props().symbol(), props().tick(), props().fees(),
                new ReaperProperties.Trend(bd(0.002), props().trend().minTradeQuoteRatio(),
                        props().trend().minTicksBetweenTrades(), props().trend().buyNotionalRatio(),
                        props().trend().feeGuardMultiplier(), props().trend().volumeThresholdQuote()),
                props().balance(), props().order(), props().risk(), props().sweeper(), props().account(),
                props().replay());
        assertFalse(RiskManager.feeGuardPasses(lowBurst.trend(), lowBurst.fees()));
        // 传入 API 拉取的低费率时（BNB 折扣后 0.075%）同样 0.2% 阈值可通过
        ReaperProperties.Fees discounted = new ReaperProperties.Fees(bd(0.00075), bd(0.00075));
        assertTrue(RiskManager.feeGuardPasses(lowBurst.trend(), discounted));
    }

    @Test
    void spreadGuardPasses() {
        // spread 0.10 / mid 100.05 ≈ 0.001 >= 0.0001 -> 通过
        assertTrue(RiskManager.spreadGuardPasses(book(100.00, 100.10), props()));
        // spread 0.005 / mid ~100 -> 0.00005 < 0.0001 -> 拦截
        assertFalse(RiskManager.spreadGuardPasses(book(99.9975, 100.0025), props()));
    }

    @Test
    void positionDriftGuard() {
        // p=0.54, drift=0.05: BUY 0.54-0.5=0.04<=0.05 允许; SELL 0.5-0.54<0 允许
        assertTrue(RiskManager.positionOk(Side.BUY, bd(0.54), props()));
        assertTrue(RiskManager.positionOk(Side.SELL, bd(0.54), props()));
        // p=0.56: BUY 0.06>0.05 拦截
        assertFalse(RiskManager.positionOk(Side.BUY, bd(0.56), props()));
    }

    @Test
    void amountCapAndMinimum() {
        // 上限 = 10000 * 0.6 / 100 = 60; 最小 = 10000 * 0.01 / 100 = 1.0
        assertEquals(0, bd(60).compareTo(RiskManager.capAmount(bd(100), props(), bd(10000), bd(100))));
        assertEquals(0, bd(0.5).compareTo(RiskManager.capAmount(bd(0.5), props(), bd(10000), bd(100))));
        assertTrue(RiskManager.amountOk(bd(2.0), props(), bd(10000), bd(100)));
        assertFalse(RiskManager.amountOk(bd(0.5), props(), bd(10000), bd(100)));
        // 小账户（quote=100）：上限 0.6, 最小 0.01 —— 数量随账户规模同比例缩小
        assertEquals(0, bd(0.6).compareTo(RiskManager.capAmount(bd(100), props(), bd(100), bd(100))));
        assertFalse(RiskManager.amountOk(bd(0.005), props(), bd(100), bd(100)));
        assertTrue(RiskManager.amountOk(bd(0.05), props(), bd(100), bd(100)));
    }

    @Test
    void sellSideSymmetry() {
        // 做空时最新价高于窗口最低价 -> x0.9
        TrendStrategy.Signal bear = new TrendStrategy.Signal(Side.SELL, bd(1.0), true, BURST);
        PriceSeries dipped = series(99, 100, 100, 100, 100, 100);
        BigDecimal amount = RiskManager.dampen(bear, dipped, book(100.00, 100.10), VOL_HIGH, 100, props());
        assertEquals(0, bd(0.9).compareTo(amount));
    }
}
