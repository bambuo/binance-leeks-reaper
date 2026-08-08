package com.reaper.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.reaper.config.ReaperProperties;
import com.reaper.market.SymbolSpec;

/**
 * 下单量换算：所有 base 资产数量由账户规模（quote 资产）× 配置比例 / 当前价格推导，
 * 与账户规模解耦——初始金额 10 / 100 / 100000 USDT 共用同一套比例参数。
 * <pre>
 *   base 数量 = quote资产 × ratio / price
 *   初始 base  = initialQuote × target / (1-target) / price   (50/50 -> base = quote/price)
 * </pre>
 * 若已注入交易所规格（{@link SymbolSpec}，启动时从 exchangeInfo 拉取），
 * 数量会抬升到 LOT_SIZE 最小值并按 stepSize 对齐——小账户按比例换算出的
 * 数量可能低于交易所最小下单量，实盘会被拒绝。
 */
public final class Sizing {

    private static final int SCALE = 8;
    private static volatile SymbolSpec spec;

    private Sizing() {
    }

    /** 注入交易所规格（ReaperBot 启动时；可空 = 不保护） */
    public static void setSpec(SymbolSpec symbolSpec) {
        spec = symbolSpec;
    }

    public static SymbolSpec spec() {
        return spec;
    }

    /** 纸面初始 base：按目标仓位与当前价格推导（与初始 quote 等比例） */
    public static BigDecimal initialBase(ReaperProperties props, BigDecimal price) {
        ReaperProperties.Balance b = props.balance();
        return props.account().paper().initialQuote()
                .multiply(b.target())
                .divide(BigDecimal.ONE.subtract(b.target()), SCALE, RoundingMode.HALF_UP)
                .divide(price, SCALE, RoundingMode.HALF_UP);
    }

    /** 平衡小单量：quote × orderSizeQuoteRatio / price，向下对齐到 stepSize */
    public static BigDecimal orderSize(ReaperProperties props, BigDecimal quote, BigDecimal price) {
        BigDecimal v = quote.multiply(props.balance().orderSizeQuoteRatio()).divide(price, SCALE, RoundingMode.HALF_UP);
        SymbolSpec s = spec;
        return s != null ? s.floorToStep(v.max(s.minQty())) : v;
    }

    /** 单 tick 最大下单量：quote × maxTradeQuoteRatio / price，向下对齐到 stepSize */
    public static BigDecimal maxTradeAmount(ReaperProperties props, BigDecimal quote, BigDecimal price) {
        BigDecimal v = quote.multiply(props.risk().maxTradeQuoteRatio()).divide(price, SCALE, RoundingMode.HALF_UP);
        SymbolSpec s = spec;
        return s != null ? s.floorToStep(v.max(s.minQty())) : v;
    }

    /**
     * 最小下单量：quote × minTradeQuoteRatio / price，
     * 抬升到交易所 LOT_SIZE 最小值并向上对齐（实盘防止 -1111 精度拒绝）。
     */
    public static BigDecimal minTradeAmount(ReaperProperties props, BigDecimal quote, BigDecimal price) {
        BigDecimal v = quote.multiply(props.trend().minTradeQuoteRatio()).divide(price, SCALE, RoundingMode.HALF_UP);
        SymbolSpec s = spec;
        return s != null ? s.ceilToStep(v.max(s.minQty())) : v;
    }

    /** 结算循环每轮固定扣除：quote × roundPenaltyQuoteRatio / price（内部结算量，无需对齐） */
    public static BigDecimal roundPenalty(ReaperProperties props, BigDecimal quote, BigDecimal price) {
        return quote.multiply(props.order().roundPenaltyQuoteRatio()).divide(price, SCALE, RoundingMode.HALF_UP);
    }

    /** 成交量阻尼阈值（行情属性，按价格折回 base 单位）：volumeThresholdQuote / price */
    public static BigDecimal volumeThreshold(ReaperProperties props, BigDecimal price) {
        return props.trend().volumeThresholdQuote().divide(price, SCALE, RoundingMode.HALF_UP);
    }
}
