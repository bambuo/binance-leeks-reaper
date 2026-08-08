package com.reaper;

import java.math.BigDecimal;
import java.util.List;

import com.reaper.market.BookSource;
import com.reaper.market.OrderBook;
import com.reaper.market.PriceSeries;

/** 测试工具：固定盘口 stub 与序列构造 */
public final class TestSupport {

    private TestSupport() {
    }

    /** 可变盘口 stub（OrderManager 的背离衰减会刷新盘口） */
    public static final class MutableBook implements BookSource {
        private volatile OrderBook book;

        public MutableBook(OrderBook book) {
            this.book = book;
        }

        public void set(OrderBook book) {
            this.book = book;
        }

        @Override
        public OrderBook latestBook() {
            return book;
        }
    }

    public static OrderBook book(double bid, double ask) {
        return new OrderBook(
                List.of(new OrderBook.Level(bd(bid), bd(1.0)),
                        new OrderBook.Level(bd(bid - 0.1), bd(1.0)),
                        new OrderBook.Level(bd(bid - 0.2), bd(1.0))),
                List.of(new OrderBook.Level(bd(ask), bd(1.0)),
                        new OrderBook.Level(bd(ask + 0.1), bd(1.0)),
                        new OrderBook.Level(bd(ask + 0.2), bd(1.0))),
                System.currentTimeMillis());
    }

    public static PriceSeries series(double... values) {
        PriceSeries series = new PriceSeries(15);
        for (double v : values) {
            series.add(bd(v));
        }
        return series;
    }

    public static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
