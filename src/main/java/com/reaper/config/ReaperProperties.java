package com.reaper.config;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 类型化配置，对应 application.yml 的 reaper.* 段。
 * 全部使用 record，构造器绑定，无 setter 魔法。
 */
@ConfigurationProperties("reaper")
public record ReaperProperties(
        Mode mode,
        String symbol,
        Tick tick,
        Fees fees,
        Trend trend,
        Balance balance,
        Order order,
        Risk risk,
        Sweeper sweeper,
        Account account,
        Replay replay
) {

    public enum Mode {
        PAPER, LIVE, REPLAY
    }

    /** 策略 tick 参数 */
    public record Tick(long intervalMs, int priceWindow) {
    }

    /** 回放模式参数（历史 aggTrades 快进重放，观察策略执行用） */
    public record Replay(long hours, long timeScale, Long startTimeMs, BigDecimal spreadPct) {
    }

    /** 手续费率（现货，单边） */
    public record Fees(BigDecimal maker, BigDecimal taker) {
    }

    /**
     * 趋势策略参数（移植自原版，阈值抬升以覆盖手续费）。
     * 下单量类参数全部为账户 quote 资产的比例，由 {@link com.reaper.strategy.Sizing}
     * 按当前价格换算成 base 数量——与账户规模解耦。
     */
    public record Trend(
            BigDecimal burstThresholdPct,
            BigDecimal minTradeQuoteRatio,
            int minTicksBetweenTrades,
            BigDecimal buyNotionalRatio,
            BigDecimal feeGuardMultiplier,
            BigDecimal volumeThresholdQuote
    ) {
    }

    /** 平衡策略参数（原版 3×0.01 档位小单，下单量为 quote 比例） */
    public record Balance(
            BigDecimal target,
            BigDecimal deadband,
            BigDecimal orderSizeQuoteRatio,
            int levels,
            BigDecimal levelStepQuote,
            long holdMs
    ) {
    }

    /** 趋势单执行循环参数（原版 200ms 挂撤 + 衰减，扣除量为 quote 比例） */
    public record Order(
            long holdMs,
            BigDecimal decay,
            BigDecimal roundPenaltyQuoteRatio,
            BigDecimal adverseDecay,
            BigDecimal adverseStepQuote,
            BigDecimal quoteSkew,
            BigDecimal quoteOffsetQuote
    ) {
    }

    /** 风控（单 tick 上限为 quote 比例） */
    public record Risk(
            BigDecimal maxTradeQuoteRatio,
            BigDecimal maxDrawdownPct,
            BigDecimal minSpreadPct,
            BigDecimal maxPositionDrift
    ) {
    }

    /** 旧订单清扫 */
    public record Sweeper(long intervalMs, long orderAgeMs) {
    }

    /** 账户（实盘 key 只经环境变量注入） */
    public record Account(String apiKey, String apiSecret, Paper paper) {

        /**
         * 纸面模式初始资产：只配 quote（如 10000 或 100 USDT），
         * base 数量由当前价格与目标仓位自动推导（见 Sizing.initialBase）。
         */
        public record Paper(BigDecimal initialQuote) {
        }
    }

    /** 基础资产（如 BTC/SNDKB）：从交易对符号推导（去掉 4 字符的计价资产后缀） */
    public String baseAsset() {
        return symbol.substring(0, symbol.length() - quoteAsset().length());
    }

    /** 计价资产（默认 USDT） */
    public String quoteAsset() {
        return symbol.endsWith("USDT") ? "USDT" : symbol.substring(symbol.length() - 4);
    }
}
