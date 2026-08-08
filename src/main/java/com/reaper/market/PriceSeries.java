package com.reaper.market;

import java.math.BigDecimal;
import java.util.ArrayDeque;

/**
 * 滚动价格序列。1-based tick 索引，tick(1) 为最新价，
 * 与 Groovy 原版负索引 p[-1..-n] 一一对应：
 *   p[-1]       -> tick(1)
 *   p[-6..-2]   -> tick(6)..tick(2)
 *   p[0..-1]    -> tick(window)..tick(1)
 */
public final class PriceSeries {

    private final int window;
    private final ArrayDeque<BigDecimal> prices = new ArrayDeque<>();

    public PriceSeries(int window) {
        this.window = window;
    }

    public synchronized void add(BigDecimal price) {
        prices.addLast(price);
        while (prices.size() > window) {
            prices.removeFirst();
        }
    }

    public synchronized boolean isFull() {
        return prices.size() >= window;
    }

    public synchronized int size() {
        return prices.size();
    }

    /** tick(1) = 最新价 */
    public synchronized BigDecimal tick(int i) {
        if (i < 1 || i > prices.size()) {
            throw new IllegalArgumentException("tick index out of range: " + i + " (size=" + prices.size() + ")");
        }
        var it = prices.descendingIterator();
        BigDecimal value = null;
        for (int k = 0; k < i; k++) {
            value = it.next();
        }
        return value;
    }

    /** tick(from)..tick(to) 的最大值，要求 from >= to >= 1 */
    public synchronized BigDecimal max(int from, int to) {
        BigDecimal max = null;
        for (int i = from; i >= to; i--) {
            BigDecimal v = tick(i);
            if (max == null || v.compareTo(max) > 0) {
                max = v;
            }
        }
        return max;
    }

    /** tick(from)..tick(to) 的最小值 */
    public synchronized BigDecimal min(int from, int to) {
        BigDecimal min = null;
        for (int i = from; i >= to; i--) {
            BigDecimal v = tick(i);
            if (min == null || v.compareTo(min) < 0) {
                min = v;
            }
        }
        return min;
    }
}
