package com.reaper.strategy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.OrderBook;

/**
 * 平衡策略，移植自原版 trading_okcoin.groovy:99-130：
 * 仓位 p（base 市值占比）偏离 50% 死区时，在盘口最优价附近挂 levels 张
 * 小单（原版 3×0.01，间隔 0.01），挂单 holdMs 后全部撤掉，
 * 只吃立刻成交的部分——收益落袋，不吃鱼尾。
 * 小单量 = 账户 quote × orderSizeQuoteRatio / price，与账户规模解耦。
 */
public final class BalanceStrategy {

    private BalanceStrategy() {
    }

    /** 一档平衡订单 */
    public record OrderRequest(Side side, BigDecimal price, BigDecimal qty) {
    }

    public static List<OrderRequest> plan(OrderBook book, BigDecimal p, BigDecimal quote, ReaperProperties props) {
        if (book.bestBid() == null || book.bestAsk() == null) {
            return List.of();
        }
        ReaperProperties.Balance cfg = props.balance();
        BigDecimal lower = cfg.target().subtract(cfg.deadband());
        BigDecimal upper = cfg.target().add(cfg.deadband());
        List<OrderRequest> orders = new ArrayList<>();
        if (p.compareTo(lower) < 0) {
            // 仓位偏低：挂小买单，从买1起逐档 +step
            BigDecimal qty = Sizing.orderSize(props, quote, book.bestBid());
            for (int i = 0; i < cfg.levels(); i++) {
                BigDecimal price = Objects.requireNonNull(book.bestBid()).add(cfg.levelStepQuote().multiply(BigDecimal.valueOf(i)));
                orders.add(new OrderRequest(Side.BUY, price, qty));
            }
        } else if (p.compareTo(upper) > 0) {
            // 仓位偏高：挂小卖单，从卖1起逐档 -step
            BigDecimal qty = Sizing.orderSize(props, quote, book.bestAsk());
            for (int i = 0; i < cfg.levels(); i++) {
                BigDecimal price = Objects.requireNonNull(book.bestAsk()).subtract(cfg.levelStepQuote().multiply(BigDecimal.valueOf(i)));
                orders.add(new OrderRequest(Side.SELL, price, qty));
            }
        }
        return orders;
    }
}
