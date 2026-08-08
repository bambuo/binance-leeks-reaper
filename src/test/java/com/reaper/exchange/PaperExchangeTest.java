package com.reaper.exchange;

import java.math.BigDecimal;

import com.reaper.TestConfigs;
import com.reaper.TestSupport;
import com.reaper.TestSupport.MutableBook;
import com.reaper.exchange.Exchange.OrderResult;
import com.reaper.exchange.Exchange.OrderStatus;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.MarketFeed.TradeTick;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.reaper.TestSupport.book;
import static com.reaper.TestSupport.bd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 纸面撮合：挂单成交/穿越成交/撤单结算/手续费 */
class PaperExchangeTest {

    private MutableBook market;
    private PaperExchange exchange;

    @BeforeEach
    void setUp() {
        market = new MutableBook(book(100.00, 100.10));
        exchange = new PaperExchange(TestConfigs.defaultProps(), market);
        // 显式初始化：initialQuote 10000 @ price 100, target 0.5 -> base = 100
        exchange.initializeAt(bd(100.00));
    }

    @Test
    void restingBuyFillsWhenTradesPrintBelow() {
        exchange.placeLimit(Side.BUY, bd(100.05), bd(0.002));
        // 成交流打在限价内
        exchange.onTrade(new TradeTick(bd(99.90), bd(0.001)));
        OrderResult after = exchange.fetchOrder("pp1");
        assertEquals(OrderStatus.PARTIALLY_FILLED, after.status());
        assertEquals(0, bd(0.001).compareTo(after.dealAmount()));

        exchange.onTrade(new TradeTick(bd(99.95), bd(0.005)));
        OrderResult done = exchange.fetchOrder("pp1");
        assertEquals(OrderStatus.FILLED, done.status());
        assertEquals(0, bd(0.002).compareTo(done.dealAmount()));
    }

    @Test
    void restingSellFillsWhenTradesPrintAbove() {
        exchange.placeLimit(Side.SELL, bd(100.15), bd(0.001));
        exchange.onTrade(new TradeTick(bd(100.20), bd(0.001)));
        OrderResult done = exchange.fetchOrder("pp1");
        assertEquals(OrderStatus.FILLED, done.status());
    }

    @Test
    void crossingOrderFillsImmediately() {
        // 买价 >= 卖1 -> 立即成交
        OrderResult result = exchange.placeLimit(Side.BUY, bd(100.20), bd(0.001));
        assertEquals(OrderStatus.FILLED, result.status());
        assertEquals(0, bd(0.001).compareTo(result.dealAmount()));
    }

    @Test
    void cancelReturnsDealAmountAndReleasesBalance() {
        exchange.placeLimit(Side.BUY, bd(100.05), bd(0.002));
        exchange.onTrade(new TradeTick(bd(99.90), bd(0.0005)));  // 部分成交 0.0005
        OrderResult cancelled = exchange.cancel("pp1");
        assertEquals(OrderStatus.CANCELLED, cancelled.status());
        assertEquals(0, bd(0.0005).compareTo(cancelled.dealAmount()));
    }

    @Test
    void buyChargesMakerFeeInBase() {
        exchange.placeLimit(Side.BUY, bd(100.00), bd(0.001));
        exchange.onTrade(new TradeTick(bd(99.90), bd(0.001)));  // 成交
        Exchange.AccountInfo info = exchange.fetchAccount();
        // base: 100 + 0.001 买入 - 0.001*0.001 手续费 = 100.000999
        assertEquals(0, bd(100.000999).compareTo(info.freeBase()));
        // quote: -0.001*100 = 10000 - 0.1 = 9999.9
        assertEquals(0, bd(9999.9).compareTo(info.freeQuote()));
    }

    @Test
    void sellChargesMakerFeeInQuote() {
        exchange.placeLimit(Side.SELL, bd(100.10), bd(0.001));
        exchange.onTrade(new TradeTick(bd(100.20), bd(0.001)));  // 成交
        Exchange.AccountInfo info = exchange.fetchAccount();
        // base: 100 - 0.001
        assertEquals(0, bd(99.999).compareTo(info.freeBase()));
        // USDT: +0.001*100.10 - 0.001*100.10*0.001 = 10000 + 0.1001 - 0.0001001 = 10000.0999999
        assertEquals(0, bd(10000.0999999).compareTo(info.freeQuote()));
    }

    @Test
    void openOrdersOnlyListsResting() {
        exchange.placeLimit(Side.BUY, bd(100.05), bd(0.001));
        exchange.placeLimit(Side.SELL, bd(100.15), bd(0.001));
        exchange.onTrade(new TradeTick(bd(99.90), bd(0.002)));  // 买单成交
        assertEquals(1, exchange.openOrders().size());
    }

    @Test
    void unknownOrderCancelIsHarmless() {
        OrderResult result = exchange.cancel("nonexistent");
        assertEquals(OrderStatus.UNKNOWN, result.status());
        assertTrue(result.dealAmount().signum() == 0);
        assertNotEquals("", result.orderId());
    }
}
