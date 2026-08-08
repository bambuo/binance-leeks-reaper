package com.reaper.market;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 盘口快照。深度按价格降序(买)/升序(卖)排列，下标 0 为最优档。
 * 报价公式移植自原版：
 *   买价 = 买1*skew + 卖1*(1-skew) + offset
 *   卖价 = 买1*(1-skew) + 卖1*skew - offset
 */
public final class OrderBook {

    public record Level(BigDecimal price, BigDecimal qty) {
    }

    private static final BigDecimal WEIGHT_1 = new BigDecimal("0.7");
    private static final BigDecimal WEIGHT_2 = new BigDecimal("0.2");
    private static final BigDecimal WEIGHT_3 = new BigDecimal("0.1");

    private final List<Level> bids;
    private final List<Level> asks;
    private final long timestamp;

    public OrderBook(List<Level> bids, List<Level> asks, long timestamp) {
        this.bids = List.copyOf(bids);
        this.asks = List.copyOf(asks);
        this.timestamp = timestamp;
    }

    public static OrderBook of(List<Level> bids, List<Level> asks) {
        return new OrderBook(bids, asks, System.currentTimeMillis());
    }

    public List<Level> bids() {
        return bids;
    }

    public List<Level> asks() {
        return asks;
    }

    public long timestamp() {
        return timestamp;
    }

    public BigDecimal bestBid() {
        return bids.isEmpty() ? null : bids.getFirst().price();
    }

    public BigDecimal bestAsk() {
        return asks.isEmpty() ? null : asks.getFirst().price();
    }

    public BigDecimal spread() {
        BigDecimal bid = bestBid();
        BigDecimal ask = bestAsk();
        return (bid == null || ask == null) ? null : ask.subtract(bid);
    }

    public boolean hasTopLevels(int n) {
        return bids.size() >= n && asks.size() >= n;
    }

    /**
     * 深度加权中价（原版）：(买1+卖1)/2*0.7 + (买2+卖2)/2*0.2 + (买3+卖3)/2*0.1
     */
    public BigDecimal deepMid() {
        if (!hasTopLevels(3)) {
            return null;
        }
        return mid(0).multiply(WEIGHT_1)
                .add(mid(1).multiply(WEIGHT_2))
                .add(mid(2).multiply(WEIGHT_3));
    }

    /**
     * 买价：买1*skew + 卖1*(1-skew) + offset
     */
    public BigDecimal quoteBid(BigDecimal skew, BigDecimal offset) {
        BigDecimal bid = bestBid();
        BigDecimal ask = bestAsk();
        if (bid == null || ask == null) {
            throw new IllegalStateException("order book empty");
        }
        return bid.multiply(skew)
                .add(ask.multiply(BigDecimal.ONE.subtract(skew)))
                .add(offset);
    }

    /**
     * 卖价：买1*(1-skew) + 卖1*skew - offset
     */
    public BigDecimal quoteAsk(BigDecimal skew, BigDecimal offset) {
        BigDecimal bid = bestBid();
        BigDecimal ask = bestAsk();
        if (bid == null || ask == null) {
            throw new IllegalStateException("order book empty");
        }
        return bid.multiply(BigDecimal.ONE.subtract(skew))
                .add(ask.multiply(skew))
                .subtract(offset);
    }

    /** 以最优价排序后的深度列表（用于纸面撮合的按价撮合） */
    public List<Level> bidsSorted() {
        var sorted = new ArrayList<>(bids);
        sorted.sort(Comparator.comparing(Level::price).reversed());
        return List.copyOf(sorted);
    }

    public List<Level> asksSorted() {
        var sorted = new ArrayList<>(asks);
        sorted.sort(Comparator.comparing(Level::price));
        return List.copyOf(sorted);
    }

    private BigDecimal mid(int i) {
        return bids.get(i).price().add(asks.get(i).price()).divide(BigDecimal.valueOf(2));
    }
}
