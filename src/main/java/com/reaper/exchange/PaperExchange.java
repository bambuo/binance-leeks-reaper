package com.reaper.exchange;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.reaper.config.ReaperProperties;
import com.reaper.exchange.Exchange.AccountInfo;
import com.reaper.exchange.Exchange.OpenOrder;
import com.reaper.exchange.Exchange.OrderResult;
import com.reaper.exchange.Exchange.OrderStatus;
import com.reaper.exchange.Exchange.Side;
import com.reaper.market.BookSource;
import com.reaper.market.MarketFeed;
import com.reaper.market.OrderBook;
import com.reaper.strategy.Sizing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纸面交易所：本地模拟撮合，与实盘共用同一套策略/风控/订单管理代码。
 * <ul>
 *   <li>挂单：价格穿越盘口（买价>=卖1）立即成交，否则挂入本地图</li>
 *   <li>挂单成交：成交流打到限价内（买单: 成交价<=限价）时按限价成交</li>
 *   <li>手续费按 maker 费率从到账资产中扣除（买: BTC, 卖: USDT）</li>
 *   <li>撤单返回已成交量，语义与原版 OKCoin 流程一致</li>
 * </ul>
 */
public final class PaperExchange implements Exchange {

    private static final Logger log = LoggerFactory.getLogger(PaperExchange.class);

    private static final class PaperOrder {
        final String id;
        final Side side;
        final BigDecimal price;
        final BigDecimal qty;
        final long placedAt;
        BigDecimal filled = BigDecimal.ZERO;
        OrderStatus status = OrderStatus.NEW;

        PaperOrder(String id, Side side, BigDecimal price, BigDecimal qty, long placedAt) {
            this.id = id;
            this.side = side;
            this.price = price;
            this.qty = qty;
            this.placedAt = placedAt;
        }
    }

    private final BookSource bookSource;
    private final ReaperProperties props;
    private final BigDecimal makerFee;
    private final Map<String, PaperOrder> orders = new HashMap<>();
    private final AtomicLong idSeq = new AtomicLong();

    private volatile boolean initialized = false;
    private BigDecimal freeBase = BigDecimal.ZERO;
    private BigDecimal freeQuote = BigDecimal.ZERO;
    private BigDecimal feeAccumBase = BigDecimal.ZERO;
    private BigDecimal feeAccumQuote = BigDecimal.ZERO;

    public PaperExchange(ReaperProperties props, BookSource bookSource) {
        this.bookSource = bookSource;
        this.props = props;
        this.makerFee = props.fees().maker();
    }

    /**
     * 显式初始化（ReaperBot 在行情就绪后调用，价格确定）：freeQuote 取配置值，
     * freeBase 按当前价格与目标仓位推导（Sizing.initialBase），
     * 保证任意 initial-quote（100 或 100000）都能跑。
     * 未调用时 fetchAccount/placeLimit 会按最新盘口懒初始化。
     */
    public synchronized void initializeAt(BigDecimal price) {
        if (!initialized && price.signum() > 0) {
            freeQuote = props.account().paper().initialQuote();
            freeBase = Sizing.initialBase(props, price);
            initialized = true;
        }
    }

    private synchronized void ensureInitialized() {
        if (!initialized) {
            initializeAt(lastPriceOrZero());
        }
    }

    /** 由 MarketDataService 的成交流驱动（构造后由 ReaperBot 注册） */
    public void onTrade(MarketFeed.TradeTick tick) {
        List<PaperOrder> matched;
        synchronized (this) {
            matched = orders.values().stream()
                    .filter(o -> o.status == OrderStatus.NEW || o.status == OrderStatus.PARTIALLY_FILLED)
                    .filter(o -> o.side == Side.BUY
                            ? tick.price().compareTo(o.price) <= 0
                            : tick.price().compareTo(o.price) >= 0)
                    .sorted((a, b) -> Long.compare(a.placedAt, b.placedAt))
                    .toList();
            BigDecimal remaining = tick.qty();
            for (PaperOrder order : matched) {
                if (remaining.signum() <= 0) {
                    break;
                }
                BigDecimal fill = remaining.min(order.qty.subtract(order.filled));
                fillOrder(order, fill);
                remaining = remaining.subtract(fill);
            }
        }
    }

    @Override
    public String name() {
        return "paper";
    }

    @Override
    public synchronized AccountInfo fetchAccount() {
        ensureInitialized();
        return new AccountInfo(freeBase, freeQuote);
    }

    @Override
    public synchronized OrderResult placeLimit(Side side, BigDecimal price, BigDecimal qty) {
        ensureInitialized();
        String id = "pp" + idSeq.incrementAndGet();
        PaperOrder order = new PaperOrder(id, side, price, qty, System.currentTimeMillis());

        // 价格穿越盘口：立即按盘口最优价成交（吃单）
        OrderBook book = bookSource.latestBook();
        if (book.hasTopLevels(1)) {
            if (side == Side.BUY && price.compareTo(book.bestAsk()) >= 0) {
                fillOrder(order, qty);
                return new OrderResult(id, order.status, order.filled);
            }
            if (side == Side.SELL && price.compareTo(book.bestBid()) <= 0) {
                fillOrder(order, qty);
                return new OrderResult(id, order.status, order.filled);
            }
        }
        orders.put(id, order);
        log.debug("paper order placed: {} {} @ {}", side, qty, price);
        return new OrderResult(id, OrderStatus.NEW, BigDecimal.ZERO);
    }

    @Override
    public synchronized OrderResult cancel(String orderId) {
        PaperOrder order = orders.get(orderId);
        if (order == null) {
            return new OrderResult(orderId, OrderStatus.UNKNOWN, BigDecimal.ZERO);
        }
        if (order.status == OrderStatus.NEW || order.status == OrderStatus.PARTIALLY_FILLED) {
            order.status = OrderStatus.CANCELLED;
        }
        return new OrderResult(orderId, order.status, order.filled);
    }

    @Override
    public synchronized OrderResult fetchOrder(String orderId) {
        PaperOrder order = orders.get(orderId);
        if (order == null) {
            return new OrderResult(orderId, OrderStatus.UNKNOWN, BigDecimal.ZERO);
        }
        return new OrderResult(orderId, order.status, order.filled);
    }

    @Override
    public synchronized List<OpenOrder> openOrders() {
        return orders.values().stream()
                .filter(o -> o.status == OrderStatus.NEW || o.status == OrderStatus.PARTIALLY_FILLED)
                .map(o -> new OpenOrder(o.id, o.placedAt))
                .toList();
    }

    /** 累计手续费（日志展示用，折算为计价资产） */
    public synchronized BigDecimal totalFeesQuote() {
        return feeAccumBase.multiply(lastPriceOrZero()).add(feeAccumQuote);
    }

    private BigDecimal lastPriceOrZero() {
        OrderBook book = bookSource.latestBook();
        BigDecimal mid = book.deepMid();
        return mid == null ? BigDecimal.ZERO : mid;
    }

    /** 成交结算：按 maker 费率从到账资产中扣手续费（买收 base, 卖收 quote） */
    private void fillOrder(PaperOrder order, BigDecimal qty) {
        BigDecimal fillPrice = order.price;
        BigDecimal fillCost = fillPrice.multiply(qty);
        if (order.side == Side.BUY) {
            BigDecimal fee = qty.multiply(makerFee);
            freeQuote = freeQuote.subtract(fillCost);
            freeBase = freeBase.add(qty).subtract(fee);
            feeAccumBase = feeAccumBase.add(fee);
            if (log.isDebugEnabled()) {
                log.debug("paper fill BUY {} @ {} (fee {} base)", qty, fillPrice, fee);
            }
        } else {
            BigDecimal fee = fillCost.multiply(makerFee);
            freeBase = freeBase.subtract(qty);
            freeQuote = freeQuote.add(fillCost).subtract(fee);
            feeAccumQuote = feeAccumQuote.add(fee);
            if (log.isDebugEnabled()) {
                log.debug("paper fill SELL {} @ {} (fee {} quote)", qty, fillPrice, fee);
            }
        }
        order.filled = order.filled.add(qty);
        if (order.filled.compareTo(order.qty) >= 0) {
            order.status = OrderStatus.FILLED;
        } else {
            order.status = OrderStatus.PARTIALLY_FILLED;
        }
    }
}
