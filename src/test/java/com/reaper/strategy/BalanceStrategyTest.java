package com.reaper.strategy;

import com.reaper.TestConfigs;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.OrderBook;
import org.junit.jupiter.api.Test;

import static com.reaper.TestSupport.book;
import static com.reaper.TestSupport.bd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 平衡策略：50% 死区触发 + 档位价格 + 下单量按账户 quote 比例（原版 0.48/0.52 死区, 3 档, 0.01 步进） */
class BalanceStrategyTest {

    private static final OrderBook BOOK = book(100.00, 100.10);

    @Test
    void noOrdersInsideDeadband() {
        assertTrue(BalanceStrategy.plan(BOOK, bd(0.50), bd(10000), TestConfigs.defaultProps()).isEmpty());
        assertTrue(BalanceStrategy.plan(BOOK, bd(0.48), bd(10000), TestConfigs.defaultProps()).isEmpty());   // 0.48 未低于 0.48
        assertTrue(BalanceStrategy.plan(BOOK, bd(0.52), bd(10000), TestConfigs.defaultProps()).isEmpty());   // 0.52 未高于 0.52
    }

    @Test
    void buysWhenBelowDeadband() {
        var orders = BalanceStrategy.plan(BOOK, bd(0.479), bd(10000), TestConfigs.defaultProps());
        assertEquals(3, orders.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(Side.BUY, orders.get(i).side());
            // 下单量 = 10000 * 0.06 / 100 = 6.0
            assertEquals(0, bd(6.0).compareTo(orders.get(i).qty()));
            // 买1 起逐档 +0.01
            assertEquals(0, orders.get(i).price().compareTo(bd(100.00).add(bd(0.01).multiply(java.math.BigDecimal.valueOf(i)))));
        }
    }

    @Test
    void sellsWhenAboveDeadband() {
        var orders = BalanceStrategy.plan(BOOK, bd(0.521), bd(10000), TestConfigs.defaultProps());
        assertEquals(3, orders.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(Side.SELL, orders.get(i).side());
            // 卖1 起逐档 -0.01
            assertEquals(0, orders.get(i).price().compareTo(bd(100.10).subtract(bd(0.01).multiply(java.math.BigDecimal.valueOf(i)))));
        }
    }

    /** 小账户：quote=100 时下单量 = 100 * 0.06 / 100 = 0.06，按比例缩小 */
    @Test
    void orderSizeScalesWithAccountSize() {
        var orders = BalanceStrategy.plan(BOOK, bd(0.479), bd(100), TestConfigs.defaultProps());
        assertEquals(0, bd(0.06).compareTo(orders.get(0).qty()));
    }

    @Test
    void emptyBookReturnsNoOrders() {
        OrderBook empty = new OrderBook(java.util.List.of(), java.util.List.of(), 0);
        assertTrue(BalanceStrategy.plan(empty, bd(0.40), bd(10000), TestConfigs.defaultProps()).isEmpty());
    }
}
