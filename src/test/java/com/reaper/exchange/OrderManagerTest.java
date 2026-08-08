package com.reaper.exchange;

import java.math.BigDecimal;
import java.util.List;

import com.reaper.TestConfigs;
import com.reaper.TestSupport;
import com.reaper.TestSupport.MutableBook;
import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.OrderResult;
import com.reaper.exchange.Exchange.OrderStatus;
import com.reaper.exchange.Exchange.Side;
import com.reaper.strategy.Sizing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static com.reaper.TestSupport.book;
import static com.reaper.TestSupport.bd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 趋势单结算循环：终止性（等比衰减保证）、衰减数学、撤单后价格背离衰减。
 */
class OrderManagerTest {

    private Exchange exchange;
    private MutableBook market;
    private OrderManager manager;

    /** holdMs=0 的配置，加速测试 */
    private static ReaperProperties fastProps() {
        ReaperProperties p = TestConfigs.defaultProps();
        ReaperProperties.Order fast = new ReaperProperties.Order(0, p.order().decay(), p.order().roundPenaltyQuoteRatio(),
                p.order().adverseDecay(), p.order().adverseStepQuote(), p.order().quoteSkew(), p.order().quoteOffsetQuote());
        return new ReaperProperties(p.mode(), p.symbol(), p.tick(), p.fees(), p.trend(), p.balance(),
                fast, p.risk(), p.sweeper(), p.account(), p.replay());
    }

    /** 测试账户 quote 资产（10000 USDT @ 价格 ~100 -> min≈1.0, penalty≈0.05） */
    private static final BigDecimal QUOTE = bd(10000);

    @BeforeEach
    void setUp() {
        exchange = mock(Exchange.class);
        market = new MutableBook(book(100.00, 100.10));
        manager = new OrderManager(market, fastProps());
        when(exchange.placeLimit(any(), any(), any())).thenAnswer(
                inv -> new OrderResult("o" + System.nanoTime(), OrderStatus.NEW, BigDecimal.ZERO));
        when(exchange.cancel(any())).thenReturn(new OrderResult("o", OrderStatus.CANCELLED, BigDecimal.ZERO));
        when(exchange.fetchOrder(any())).thenReturn(new OrderResult("o", OrderStatus.CANCELLED, BigDecimal.ZERO));
    }

    /** 全部未成交：每轮 (remaining - penalty) * decay，数学上必然收敛到 < min */
    @Test
    void terminatesWhenNothingFills() {
        OrderManager.TradeExecution result = manager.executeTrend(exchange, Side.BUY, bd(2.0), bd(100.05), QUOTE);
        assertEquals(0, result.filledQty().signum());
        // 期望轮数：a_{n+1} = (a_n - penalty) * 0.98，直到 < min（min/penalty 由 Sizing 换算）
        int expected = expectedRounds(bd(2.0), BigDecimal.ZERO);
        assertEquals(expected, result.rounds());
        assertTrue(expected > 1);
        // 每轮都实际下了单
        verify(exchange, atLeast(expected)).placeLimit(eq(Side.BUY), any(), any());
    }

    /** 部分成交：成交额从剩余量中扣除 */
    @Test
    void subtractsFillsFromRemaining() {
        when(exchange.fetchOrder(any())).thenReturn(
                new OrderResult("o", OrderStatus.PARTIALLY_FILLED, bd(0.001)));
        OrderManager.TradeExecution result = manager.executeTrend(exchange, Side.BUY, bd(2.0), bd(100.05), QUOTE);
        // 每轮固定成交 0.001, 直到剩余 < min
        int expected = expectedRounds(bd(2.0), bd(0.001));
        assertEquals(expected, result.rounds());
        assertEquals(0, bd(0.001).multiply(bd(expected)).compareTo(result.filledQty()));
        assertTrue(expected > 1);
    }

    /** 按衰减公式逐轮推导期望轮数（BigDecimal 精确计算） */
    private int expectedRounds(BigDecimal start, BigDecimal perRoundFill) {
        ReaperProperties p = fastProps();
        BigDecimal min = Sizing.minTradeAmount(p, QUOTE, bd(100.05));
        BigDecimal penalty = Sizing.roundPenalty(p, QUOTE, bd(100.05));
        BigDecimal remaining = start;
        int rounds = 0;
        while (remaining.compareTo(min) >= 0) {
            remaining = remaining.subtract(perRoundFill).subtract(penalty)
                    .multiply(p.order().decay());
            rounds++;
        }
        return rounds;
    }

    /** 撤单后价格背离提单价：每背离 0.1 quote 衰减 0.99 并上抬提单价 */
    @Test
    void adverseMoveDecaysAndRatchetsPrice() {
        // quoteBid = 100.5*0.618 + 100.6*0.382 + 0.01 = 100.5482
        market.set(book(100.50, 100.60));
        manager.executeTrend(exchange, Side.BUY, bd(2.0), bd(100.05), QUOTE);

        ArgumentCaptor<BigDecimal> priceCaptor = ArgumentCaptor.forClass(BigDecimal.class);
        verify(exchange, atLeast(2)).placeLimit(eq(Side.BUY), priceCaptor.capture(), any());
        List<BigDecimal> prices = priceCaptor.getAllValues();
        assertEquals(0, bd(100.05).compareTo(prices.get(0)));
        // 100.5482 - 100.05 = 0.4982 -> 4 步 x0.1: 100.45 (第 5 步差 0.0982 < 0.1 停止)
        assertEquals(0, bd(100.45).compareTo(prices.get(1)));
    }

    /** 价格反向有利（贴回提单价）时不衰减 */
    @Test
    void noDecayWhenPriceComesBack() {
        // quoteBid = 100.00*0.618+100.10*0.382+0.01 = 100.0482, 提单价 100.05 -> 差 -0.0018 无衰减
        manager.executeTrend(exchange, Side.BUY, bd(2.0), bd(100.05), QUOTE);
        ArgumentCaptor<BigDecimal> priceCaptor = ArgumentCaptor.forClass(BigDecimal.class);
        verify(exchange, atLeast(2)).placeLimit(eq(Side.BUY), priceCaptor.capture(), any());
        List<BigDecimal> prices = priceCaptor.getAllValues();
        assertEquals(0, bd(100.05).compareTo(prices.get(1)));
    }
}
