package com.reaper.exchange;

import java.math.BigDecimal;

import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.OrderResult;
import com.reaper.exchange.Exchange.OrderStatus;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.BookSource;
import com.reaper.market.OrderBook;
import com.reaper.market.SymbolSpec;
import com.reaper.strategy.Sizing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 趋势单执行循环，移植自原版 trading_okcoin.groovy:215-254：
 * <pre>
 *   while (tradeAmount >= minAmount):
 *     挂限价单 @ price
 *     等 holdMs 后撤单
 *     轮询到撤单完成
 *     tradeAmount -= dealAmount; tradeAmount -= roundPenalty; tradeAmount *= decay
 *     若撤单成功且价格已背离提单价: 每背离 adverseStepQuote 衰减 adverseDecay, 并上抬/下压提单价
 * </pre>
 * 每轮固定扣减 + 等比衰减保证循环必然终止。
 */
public final class OrderManager {

    private static final Logger log = LoggerFactory.getLogger(OrderManager.class);

    /** 一次趋势交易的执行结果 */
    public record TradeExecution(Side side, BigDecimal requestedQty, BigDecimal filledQty, int rounds) {
    }

    private final BookSource bookSource;
    private final ReaperProperties props;

    public OrderManager(BookSource bookSource, ReaperProperties props) {
        this.bookSource = bookSource;
        this.props = props;
    }

    public TradeExecution executeTrend(Exchange exchange, Side side, BigDecimal amount,
                                       BigDecimal tradePrice, BigDecimal quote) {
        ReaperProperties.Order cfg = props.order();
        BigDecimal minAmount = Sizing.minTradeAmount(props, quote, tradePrice);
        BigDecimal roundPenalty = Sizing.roundPenalty(props, quote, tradePrice);
        BigDecimal remaining = amount;
        BigDecimal price = tradePrice;
        BigDecimal totalFilled = BigDecimal.ZERO;
        int rounds = 0;

        while (remaining.compareTo(minAmount) >= 0) {
            // 数量对齐交易所 stepSize（向下），低于最小量则停止
            SymbolSpec spec = Sizing.spec();
            BigDecimal qty = remaining;
            if (spec != null) {
                qty = spec.floorToStep(remaining.max(spec.minQty()));
                if (qty.compareTo(spec.minQty()) < 0) {
                    log.debug("remaining {} below exchange minQty after alignment, stopping", remaining);
                    break;
                }
                price = spec.alignPrice(price);
            }
            OrderResult placed;
            try {
                placed = exchange.placeLimit(side, price, qty);
            } catch (Exception e) {
                log.error("placeLimit failed (side={}, price={}, qty={}), aborting trend execution: {}",
                        side, price, qty, e.getMessage());
                break;
            }
            sleepQuietly(cfg.holdMs());
            try {
                exchange.cancel(placed.orderId());
            } catch (Exception e) {
                log.warn("cancel failed for {}: {}", placed.orderId(), e.getMessage());
            }
            OrderResult order = pollSettled(exchange, placed.orderId());
            log.warn("TRADING: {} price: {}, amount: {}, dealAmount: {}, status: {}",
                    side == Side.BUY ? "++" : "--",
                    String.format("%.2f", price),
                    String.format("%.3f", remaining),
                    String.format("%.3f", order.dealAmount()),
                    order.status());

            remaining = remaining.subtract(order.dealAmount())
                    .subtract(roundPenalty)
                    .multiply(cfg.decay());
            totalFilled = totalFilled.add(order.dealAmount());
            rounds++;

            // 撤单后价格背离提单价：削减剩余力度（原版 243-253 行）
            if (order.status() == OrderStatus.CANCELLED && bookSource.latestBook().hasTopLevels(1)) {
                OrderBook book = bookSource.latestBook();
                if (side == Side.BUY) {
                    while (book.quoteBid(cfg.quoteSkew(), cfg.quoteOffsetQuote())
                            .subtract(price).compareTo(cfg.adverseStepQuote()) > 0) {
                        remaining = remaining.multiply(cfg.adverseDecay());
                        price = price.add(cfg.adverseStepQuote());
                    }
                } else {
                    while (book.quoteAsk(cfg.quoteSkew(), cfg.quoteOffsetQuote())
                            .subtract(price).compareTo(cfg.adverseStepQuote().negate()) < 0) {
                        remaining = remaining.multiply(cfg.adverseDecay());
                        price = price.subtract(cfg.adverseStepQuote());
                    }
                }
            }
        }
        return new TradeExecution(side, amount, totalFilled, rounds);
    }

    /** 轮询直到撤单完成（状态离开 PENDING_CANCEL） */
    private OrderResult pollSettled(Exchange exchange, String orderId) {
        long deadline = System.currentTimeMillis() + 3000;
        OrderResult order = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                order = exchange.fetchOrder(orderId);
            } catch (Exception e) {
                log.warn("fetchOrder failed for {}: {}", orderId, e.getMessage());
            }
            if (order != null && order.status() != OrderStatus.PENDING_CANCEL) {
                return order;
            }
            sleepQuietly(50);
        }
        return order != null ? order : new OrderResult(orderId, OrderStatus.UNKNOWN, BigDecimal.ZERO);
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
