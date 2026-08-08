package com.reaper.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.OrderBook;
import com.reaper.market.PriceSeries;

/**
 * 风控：9 重力度阻尼（原版 203-213 行）+ 手续费守卫 + 价差守卫 + 下单量上限。
 * 纯函数，无副作用。
 */
public final class RiskManager {

    private static final BigDecimal D_0_8 = new BigDecimal("0.8");
    private static final BigDecimal D_0_9 = new BigDecimal("0.9");

    private RiskManager() {
    }

    /**
     * 下单力度调降（原版逐条移植）：
     * <ol>
     *   <li>成交量低于阈值，按比例缩减</li>
     *   <li>距上次交易 <5/<10 tick，各 ×0.8（启动冷却）</li>
     *   <li>价格未创窗口新高/新低，×0.9（动量回落）</li>
     *   <li>单 tick 波动 > 2/3/4×burst，各 ×0.9</li>
     *   <li>盘口价差 > 2/3/4×burst，各 ×0.9</li>
     * </ol>
     */
    public static BigDecimal dampen(TrendStrategy.Signal signal, PriceSeries prices, OrderBook book,
                                    BigDecimal volume, int numTick, ReaperProperties props) {
        BigDecimal amount = signal.amount();
        BigDecimal burst = signal.burstPrice();

        // 1. 小成交量的趋势成功率低，减小力度（阈值按价格折回 base 单位）
        BigDecimal volThreshold = Sizing.volumeThreshold(props, prices.tick(1));
        if (volume.compareTo(volThreshold) < 0 && volThreshold.signum() > 0) {
            amount = amount.multiply(volume.divide(volThreshold, 8, RoundingMode.HALF_UP));
        }
        // 2. 过度频繁交易有害，减小力度
        if (numTick < 5) {
            amount = amount.multiply(D_0_8);
        }
        if (numTick < 10) {
            amount = amount.multiply(D_0_8);
        }
        // 3. 短时价格波动过大，减小力度
        if (signal.side() == Side.BUY && prices.tick(1).compareTo(prices.max(prices.size(), 1)) < 0) {
            amount = amount.multiply(D_0_9);
        }
        if (signal.side() == Side.SELL && prices.tick(1).compareTo(prices.min(prices.size(), 1)) > 0) {
            amount = amount.multiply(D_0_9);
        }
        // 4. 单 tick 波动过大，减小力度
        BigDecimal tickMove = prices.tick(1).subtract(prices.tick(2)).abs();
        for (int i = 2; i <= 4; i++) {
            if (tickMove.compareTo(burst.multiply(BigDecimal.valueOf(i))) > 0) {
                amount = amount.multiply(D_0_9);
            }
        }
        // 5. 盘口价差过大，减小力度
        BigDecimal spread = book.spread();
        if (spread != null) {
            for (int i = 2; i <= 4; i++) {
                if (spread.compareTo(burst.multiply(BigDecimal.valueOf(i))) > 0) {
                    amount = amount.multiply(D_0_9);
                }
            }
        }
        return amount;
    }

    /**
     * 手续费守卫：突破幅度必须覆盖 (taker+maker)×feeGuardMultiplier 的往返成本，
     * 否则期望利润为负，不开仓。
     * fees 传实际费率（live 模式由 /api/v3/account/commission 拉取，失败回退配置）。
     */
    public static boolean feeGuardPasses(ReaperProperties.Trend trend, ReaperProperties.Fees fees) {
        BigDecimal required = fees.taker().add(fees.maker())
                .multiply(trend.feeGuardMultiplier());
        return trend.burstThresholdPct().compareTo(required) >= 0;
    }

    /** 价差守卫：盘口价差/中价低于最小阈值（流动性不足）不开仓 */
    public static boolean spreadGuardPasses(OrderBook book, ReaperProperties props) {
        BigDecimal spread = book.spread();
        BigDecimal mid = book.deepMid();
        if (spread == null || mid == null || mid.signum() == 0) {
            return false;
        }
        return spread.divide(mid, 10, RoundingMode.HALF_UP)
                .compareTo(props.risk().minSpreadPct()) >= 0;
    }

    /** 仓位漂移守卫：开仓方向不得把仓位推离目标 ± maxPositionDrift 之外 */
    public static boolean positionOk(Side side, BigDecimal p, ReaperProperties props) {
        BigDecimal drift = props.risk().maxPositionDrift();
        if (side == Side.BUY) {
            return p.subtract(props.balance().target()).compareTo(drift) <= 0;
        }
        return props.balance().target().subtract(p).compareTo(drift) <= 0;
    }

    /** 单 tick 下单量上限：账户 quote × maxTradeQuoteRatio / price */
    public static BigDecimal capAmount(BigDecimal amount, ReaperProperties props, BigDecimal quote, BigDecimal price) {
        return amount.min(Sizing.maxTradeAmount(props, quote, price));
    }

    /** 下单量下限过滤（小于最小交易量则不操作，原版 0.1 BTC 门槛） */
    public static boolean amountOk(BigDecimal amount, ReaperProperties props, BigDecimal quote, BigDecimal price) {
        return amount.compareTo(Sizing.minTradeAmount(props, quote, price)) >= 0;
    }
}
