package com.reaper.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange;
import com.reaper.exchange.Exchange.AccountInfo;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.OrderBook;
import com.reaper.market.PriceSeries;

/**
 * 趋势策略，移植自原版 trading_okcoin.groovy:177-196 的触发条件：
 * <pre>
 *   A: p[-1] - max(p[-6..-2]) > burst          -> 突破前 5 tick 最高价
 *   B: p[-1] - max(p[-6..-3]) > burst          -> 剔除前 tick 后仍创新高
 *   C: p[-1] > p[-2]                           -> 最后一根上涨
 *   bull = numTick>2 && (A || (B && C))        (bear 对称)
 * </pre>
 * 纯函数，无副作用，可直接单测。
 */
public final class TrendStrategy {

    private TrendStrategy() {
    }

    /** 趋势信号 */
    public record Signal(Side side, BigDecimal amount, boolean triggered, BigDecimal burstPrice) {

        static Signal none() {
            return new Signal(null, BigDecimal.ZERO, false, BigDecimal.ZERO);
        }
    }

    /**
     * @param prices   滚动价格序列（>=6 tick 才有意义）
     * @param book     盘口（用于买/卖报价）
     * @param account  可用余额（买入用 free USDT，卖出用 free BTC，原版 0.99 系数）
     * @param cfg      趋势参数
     * @param numTick  距上次交易的 tick 数
     */
    public static Signal evaluate(PriceSeries prices, OrderBook book, AccountInfo account,
                                  ReaperProperties.Trend cfg, ReaperProperties.Order orderCfg, int numTick) {
        if (!prices.isFull() || numTick < cfg.minTicksBetweenTrades()) {
            return Signal.none();
        }
        BigDecimal last = prices.tick(1);
        BigDecimal burst = last.multiply(cfg.burstThresholdPct());

        boolean bull = last.subtract(prices.max(6, 2)).compareTo(burst) > 0
                || (last.subtract(prices.max(6, 3)).compareTo(burst) > 0
                && last.compareTo(prices.tick(2)) > 0);
        boolean bear = last.subtract(prices.min(6, 2)).compareTo(burst.negate()) < 0
                || (last.subtract(prices.min(6, 3)).compareTo(burst.negate()) < 0
                && last.compareTo(prices.tick(2)) < 0);

        if (bull && account.freeQuote().signum() > 0) {
            BigDecimal bid = book.quoteBid(orderCfg.quoteSkew(), orderCfg.quoteOffsetQuote());
            BigDecimal amount = account.freeQuote()
                    .divide(bid, 8, RoundingMode.HALF_UP)
                    .multiply(cfg.buyNotionalRatio());
            return new Signal(Side.BUY, amount, true, burst);
        }
        if (bear && account.freeBase().signum() > 0) {
            return new Signal(Side.SELL, account.freeBase(), true, burst);
        }
        return Signal.none();
    }
}
