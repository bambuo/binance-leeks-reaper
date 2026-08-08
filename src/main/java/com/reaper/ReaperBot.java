package com.reaper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.reaper.account.AccountState;
import com.reaper.config.ReaperProperties;
import com.reaper.exchange.BinanceExchange;
import com.reaper.exchange.Exchange;
import com.reaper.exchange.OrderManager;
import com.reaper.exchange.PaperExchange;
import com.reaper.market.MarketFeed;
import com.reaper.market.OrderBook;
import com.reaper.market.PriceSeries;
import com.reaper.market.SymbolSpec;
import com.reaper.strategy.BalanceStrategy;
import com.reaper.strategy.RiskManager;
import com.reaper.strategy.Sizing;
import com.reaper.strategy.TrendStrategy;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 编排核心，对应原版三线程：
 * <ul>
 *   <li>{@link #tick()}   主循环：趋势策略（tick.interval-ms 节流）</li>
 *   <li>{@link #balance()} 平衡线程：50% 再平衡 + 账户状态刷新（500ms）</li>
 *   <li>{@link #sweep()}  旧订单清扫（60s）</li>
 * </ul>
 * 趋势交易期间 trading 置位，平衡线程让路——与原版 94-97 行一致。
 */
@Component
public class ReaperBot {

    private static final Logger log = LoggerFactory.getLogger(ReaperBot.class);

    private final MarketFeed market;
    private final Exchange exchange;
    private final OrderManager orderManager;
    private final AccountState accountState;
    private final ReaperProperties props;
    private final ObjectMapper mapper;

    private final AtomicBoolean trading = new AtomicBoolean(false);
    private final AtomicBoolean balancing = new AtomicBoolean(false);
    private long numTick = 0;
    private boolean haltedLogged = false;
    private boolean replayDoneLogged = false;
    /** 实际手续费率：live 模式启动时从 API 拉取，失败或 paper 模式用配置值 */
    private volatile ReaperProperties.Fees effectiveFees;

    public ReaperBot(MarketFeed market, Exchange exchange, OrderManager orderManager,
                     AccountState accountState, ReaperProperties props, ObjectMapper mapper) {
        this.market = market;
        this.exchange = exchange;
        this.orderManager = orderManager;
        this.accountState = accountState;
        this.props = props;
        this.mapper = mapper;
        this.effectiveFees = props.fees();
    }

    @PostConstruct
    public void start() {
        // 拉取交易对规格（LOT_SIZE/tickSize），供 Sizing 做最小量与精度保护；失败则不保护
        SymbolSpec symbolSpec = SymbolSpec.fetch(mapper, props.symbol());
        if (symbolSpec != null) {
            Sizing.setSpec(symbolSpec);
            log.info("symbol spec: minQty={}, stepSize={}, tickSize={}",
                    symbolSpec.minQty(), symbolSpec.stepSize(), symbolSpec.tickSize());
        } else {
            log.warn("symbol spec fetch failed, exchange precision protection disabled");
        }
        market.start();
        boolean ready = market.awaitInitialData(Duration.ofSeconds(30));
        if (exchange instanceof PaperExchange paper) {
            market.addTradeListener(paper::onTrade);
            BigDecimal mid = market.latestBook().deepMid();
            if (mid != null) {
                paper.initializeAt(mid);
                log.info("paper account initialized: {} {} + {} {}",
                        paper.fetchAccount().freeBase(), props.baseAsset(),
                        paper.fetchAccount().freeQuote(), props.quoteAsset());
            }
        }
        // 实盘：查询真实手续费率（含 VIP 等级与 BNB 折扣），失败回退配置值
        if (exchange instanceof BinanceExchange live) {
            try {
                BinanceExchange.CommissionRates rates = live.fetchCommissionRates();
                this.effectiveFees = new ReaperProperties.Fees(rates.maker(), rates.taker());
                log.info("live commission rates: maker={}, taker={}", rates.maker(), rates.taker());
            } catch (Exception e) {
                log.warn("fetchCommissionRates failed, using configured fees (maker={}, taker={}): {}",
                        effectiveFees.maker(), effectiveFees.taker(), e.getMessage());
            }
        }
        log.info("market data ready: {}, exchange: {}", ready, exchange.name());
    }

    /** 主循环：趋势策略 */
    @Scheduled(fixedDelayString = "${reaper.tick.interval-ms}")
    public void tick() {
        try {
            // 回放模式：行情播完后停止策略循环
            if (market.isFinished()) {
                if (!replayDoneLogged) {
                    AccountState.Snapshot state = accountState.get();
                    log.warn(String.format(
                            "REPLAY COMPLETE: final net=%.2f, p=%.4f, %s=%.4f, %s=%.2f - Ctrl+C to exit",
                            state.netValue(), state.p(),
                            props.baseAsset(), state.base(),
                            props.quoteAsset(), state.quote()));
                    replayDoneLogged = true;
                }
                return;
            }
            if (!market.ready()) {
                return;
            }
            if (accountState.halted()) {
                if (!haltedLogged) {
                    log.error("CIRCUIT BREAKER: drawdown exceeded {}%, trading halted", props.risk().maxDrawdownPct());
                    haltedLogged = true;
                }
                return;
            }
            market.pumpVolume();
            numTick++;

            PriceSeries prices = market.priceSeries();
            OrderBook book = market.latestBook();
            AccountState.Snapshot state = accountState.get();
            BigDecimal volume = market.volume();

            TrendStrategy.Signal signal = TrendStrategy.evaluate(prices, book,
                    new Exchange.AccountInfo(state.base(), state.quote()),
                    props.trend(), props.order(), (int) Math.min(numTick, Integer.MAX_VALUE));

            if (signal.triggered()) {
                boolean feeOk = RiskManager.feeGuardPasses(props.trend(), effectiveFees);
                boolean spreadOk = RiskManager.spreadGuardPasses(book, props);
                boolean posOk = RiskManager.positionOk(signal.side(), state.p(), props);
                BigDecimal amount = RiskManager.dampen(signal, prices, book, volume,
                        (int) Math.min(numTick, Integer.MAX_VALUE), props);
                amount = RiskManager.capAmount(amount, props, state.quote(), prices.tick(1));

                if (!feeOk) {
                    log.warn("fee guard blocked: burst {} < required", props.trend().burstThresholdPct());
                } else if (!spreadOk) {
                    log.warn("spread guard blocked");
                } else if (!posOk) {
                    log.warn("position drift guard blocked: p={}", state.p());
                } else if (!RiskManager.amountOk(amount, props, state.quote(), prices.tick(1))) {
                    log.debug("amount below minimum after dampening: {}", amount);
                } else {
                    trading.set(true);
                    try {
                        BigDecimal tradePrice = signal.side() == Exchange.Side.BUY
                                ? book.quoteBid(props.order().quoteSkew(), props.order().quoteOffsetQuote())
                                : book.quoteAsk(props.order().quoteSkew(), props.order().quoteOffsetQuote());
                        OrderManager.TradeExecution execution =
                                orderManager.executeTrend(exchange, signal.side(), amount, tradePrice, state.quote());
                        log.warn(String.format("TREND DONE %s: requested %.6f %s, filled %.6f %s in %d rounds",
                                signal.side(), execution.requestedQty(), props.baseAsset(),
                                execution.filledQty(), props.baseAsset(), execution.rounds()));
                        numTick = 0;
                    } finally {
                        trading.set(false);
                    }
                }
            }

            log.info("tick: {}, net: {}, p: {} - {}/{}, v: {}, dd: {}",
                    String.format("%.2f", prices.tick(1)),
                    String.format("%.2f", state.netValue()),
                    String.format("%.4f", state.p()),
                    String.format("%.4f", state.base()),
                    String.format("%.2f", state.quote()),
                    String.format("%.3f", volume),
                    String.format("%.4f", state.drawdown()));
        } catch (Exception e) {
            log.error("unhandled tick error", e);
        }
    }

    /** 平衡线程：账户刷新 + 50% 再平衡小单 */
    @Scheduled(fixedDelay = 500)
    public void balance() {
        if (trading.get() || balancing.getAndSet(true)) {
            return;
        }
        try {
            if (!market.ready()) {
                return;
            }
            BigDecimal price = market.latestBook().deepMid();
            Exchange.AccountInfo info = fetchAccountSafe();
            if (info != null) {
                accountState.update(info.freeBase(), info.freeQuote(), price);
            }
            List<BalanceStrategy.OrderRequest> plan =
                    BalanceStrategy.plan(market.latestBook(), accountState.get().p(), info != null ? info.freeQuote() : BigDecimal.ZERO, props);
            if (plan.isEmpty()) {
                return;
            }
            // 挂小单 → 等 holdMs → 全部撤单（只吃立刻成交）
            List<String> placedIds = new ArrayList<>();
            for (BalanceStrategy.OrderRequest req : plan) {
                try {
                    placedIds.add(exchange.placeLimit(req.side(), req.price(), req.qty()).orderId());
                } catch (Exception e) {
                    log.warn("balance place failed {} {} @ {}: {}",
                            req.side(), req.qty(), req.price(), e.getMessage());
                }
            }
            sleepQuietly(props.balance().holdMs());
            for (String orderId : placedIds) {
                try {
                    exchange.cancel(orderId);
                } catch (Exception e) {
                    log.warn("balance cancel failed {}: {}", orderId, e.getMessage());
                }
            }
            Exchange.AccountInfo refreshed = fetchAccountSafe();
            if (refreshed != null) {
                accountState.update(refreshed.freeBase(), refreshed.freeQuote(), price);
            }
            log.info("balance rebalance done: p={} -> planned {} orders",
                    accountState.get().p(), plan.size());
        } catch (Exception e) {
            log.error("balance error", e);
        } finally {
            balancing.set(false);
        }
    }

    /** 旧订单清扫（原版 140-151 行） */
    @Scheduled(fixedDelayString = "${reaper.sweeper.interval-ms}")
    public void sweep() {
        try {
            long cutoff = System.currentTimeMillis() - props.sweeper().orderAgeMs();
            for (Exchange.OpenOrder order : exchange.openOrders()) {
                if (order.placedAt() < cutoff) {
                    log.warn("sweeping stale order {}", order.orderId());
                    try {
                        exchange.cancel(order.orderId());
                    } catch (Exception e) {
                        log.warn("sweep cancel failed {}: {}", order.orderId(), e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.error("sweep error", e);
        }
    }

    private Exchange.AccountInfo fetchAccountSafe() {
        try {
            return exchange.fetchAccount();
        } catch (Exception e) {
            log.warn("fetchAccount failed: {}", e.getMessage());
            return null;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
