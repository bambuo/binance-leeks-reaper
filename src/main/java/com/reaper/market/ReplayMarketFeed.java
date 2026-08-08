package com.reaper.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.binance.connector.client.impl.SpotClientImpl;
import com.binance.connector.client.enums.DefaultUrls;
import com.reaper.config.ReaperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.reaper.market.MarketFeed.TradeTick;

/**
 * 历史回放行情源：从 Binance 拉取历史 aggTrades（公开 REST，免费），快进重放。
 * <ul>
 *   <li>历史数据没有盘口，用最后成交价 ± 配置价差合成盘口（近似报价/价差守卫用）</li>
 *   <li>价格序列直接喂成交价（原版喂的是盘口深度加权中价，回放下等价）</li>
 *   <li>成交流实时通知纸面撮合，成交/撤单语义与实时模式一致</li>
 * </ul>
 * 用于确定性观察趋势策略执行路径，而不必等真实行情出现 0.3% 突破。
 */
public final class ReplayMarketFeed implements MarketFeed {

    private static final Logger log = LoggerFactory.getLogger(ReplayMarketFeed.class);
    private static final int FETCH_LIMIT = 1000;
    /** 单笔喂送 sleep 上限，防止异常稀疏的成交拖慢回放 */
    private static final long MAX_STEP_SLEEP_MS = 100;

    /** 一条聚合成交 */
    public record AggTrade(BigDecimal price, BigDecimal qty, long timeMs, long aggId) {
    }

    private final ObjectMapper mapper;
    private final String symbol;
    private final int priceWindow;
    private final long startTimeMs;
    private final long endTimeMs;
    private final long timeScale;
    private final long tickIntervalMs;
    private final BigDecimal spreadPct;

    private final PriceSeries priceSeries;
    private final AtomicReference<OrderBook> bookRef = new AtomicReference<>(emptyBook());
    private final List<Consumer<TradeTick>> tradeListeners = new ArrayList<>();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final CountDownLatch initialData = new CountDownLatch(1);

    private final Object volumeLock = new Object();
    private BigDecimal pendingVolume = BigDecimal.ZERO;
    private BigDecimal volume = BigDecimal.ZERO;
    private volatile long lastUpdateTime = 0;
    private volatile Thread feedThread;

    public ReplayMarketFeed(ObjectMapper mapper, ReaperProperties props) {
        this.mapper = mapper;
        this.symbol = props.symbol();
        this.priceWindow = props.tick().priceWindow();
        ReaperProperties.Replay replay = props.replay();
        this.timeScale = replay.timeScale();
        this.tickIntervalMs = props.tick().intervalMs();
        this.spreadPct = replay.spreadPct();
        long now = System.currentTimeMillis();
        this.endTimeMs = now;
        this.startTimeMs = replay.startTimeMs() != null
                ? replay.startTimeMs()
                : now - replay.hours() * 3_600_000L;
        this.priceSeries = new PriceSeries(priceWindow);
    }

    /** 从 REST 拉取历史成交（startTime 定位起点 + fromId 翻页），返回按时间升序的列表 */
    static List<AggTrade> fetchHistory(ObjectMapper mapper, String symbol, long startTimeMs, long endTimeMs) {
        var market = new SpotClientImpl(DefaultUrls.PROD_URL).createMarket();
        List<AggTrade> all = new ArrayList<>();
        boolean first = true;
        Long nextFromId = null;
        while (true) {
            Map<String, Object> params = first
                    ? Map.of("symbol", symbol, "startTime", startTimeMs, "limit", FETCH_LIMIT)
                    : Map.of("symbol", symbol, "fromId", nextFromId, "limit", FETCH_LIMIT);
            String json = market.aggTrades(params);
            List<AggTrade> batch;
            try {
                batch = parseAggTrades(json, mapper);
            } catch (Exception e) {
                throw new IllegalStateException("failed to parse aggTrades response", e);
            }
            if (batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
            AggTrade last = batch.getLast();
            if (!first && last.aggId() <= nextFromId - 1) {
                break;  // 游标未前进，防死循环
            }
            if (last.timeMs() >= endTimeMs) {
                break;
            }
            if (batch.size() < FETCH_LIMIT && !first) {
                break;  // 数据拉尽
            }
            nextFromId = last.aggId() + 1;
            first = false;
            // 拉取太慢时放弃（防止窗口过大卡死启动）
            if (all.size() > 2_000_000) {
                log.warn("replay window too large, truncated at {} trades", all.size());
                break;
            }
        }
        log.info("replay fetched {} aggTrades ({} -> {})", all.size(), startTimeMs, endTimeMs);
        return all;
    }

    /** 解析 aggTrades JSON 数组 */
    static List<AggTrade> parseAggTrades(String json, ObjectMapper mapper) throws Exception {
        JsonNode array = mapper.readTree(json);
        List<AggTrade> trades = new ArrayList<>(array.size());
        for (JsonNode t : array) {
            trades.add(new AggTrade(
                    new BigDecimal(t.get("p").asString()),
                    new BigDecimal(t.get("q").asString()),
                    t.get("T").asLong(),
                    t.get("a").asLong()));
        }
        return trades;
    }

    /** 合成盘口：以成交价为中心，±spreadPct 构建 3 档（qty 均为 1 BTC，撮合只关心价格） */
    static OrderBook syntheticBook(BigDecimal price, BigDecimal spreadPct) {
        BigDecimal half = price.multiply(spreadPct).divide(BigDecimal.valueOf(2), 8, RoundingMode.HALF_UP);
        List<OrderBook.Level> bids = new ArrayList<>(3);
        List<OrderBook.Level> asks = new ArrayList<>(3);
        for (int i = 1; i <= 3; i++) {
            BigDecimal step = half.multiply(BigDecimal.valueOf(i));
            bids.add(new OrderBook.Level(price.subtract(step), BigDecimal.ONE));
            asks.add(new OrderBook.Level(price.add(step), BigDecimal.ONE));
        }
        return new OrderBook(bids, asks, System.currentTimeMillis());
    }

    @Override
    public void start() {
        if (started.getAndSet(true)) {
            return;
        }
        List<AggTrade> history = fetchHistory(mapper, symbol, startTimeMs, endTimeMs);
        if (history.isEmpty()) {
            throw new IllegalStateException("no aggTrades fetched for replay window");
        }
        feedThread = new Thread(() -> feedLoop(history), "replay-feed");
        feedThread.start();
    }

    @Override
    public boolean awaitInitialData(Duration timeout) {
        try {
            return initialData.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public boolean ready() {
        return bookRef.get().hasTopLevels(3) && priceSeries.isFull();
    }

    @Override
    public PriceSeries priceSeries() {
        return priceSeries;
    }

    @Override
    public OrderBook latestBook() {
        return bookRef.get();
    }

    @Override
    public BigDecimal volume() {
        synchronized (volumeLock) {
            return volume;
        }
    }

    @Override
    public BigDecimal pumpVolume() {
        synchronized (volumeLock) {
            BigDecimal newVol = pendingVolume;
            pendingVolume = BigDecimal.ZERO;
            volume = volume.multiply(new BigDecimal("0.7"))
                    .add(newVol.multiply(new BigDecimal("0.3")));
            return volume;
        }
    }

    @Override
    public void addTradeListener(Consumer<TradeTick> listener) {
        synchronized (tradeListeners) {
            tradeListeners.add(listener);
        }
    }

    @Override
    public long lastUpdateTime() {
        return lastUpdateTime;
    }

    @Override
    public boolean isFinished() {
        return finished.get();
    }

    @Override
    public void close() {
        if (feedThread != null) {
            feedThread.interrupt();
        }
    }

    /**
     * 按成交的真实时间间隔快进喂送（timeScale 加速）。
     * 价格序列的推进节奏对齐策略 tick：每经过 tickIntervalMs × timeScale 的真实
     * 行情时间，用当前成交价推进一步（原版每 tick 更新一次价格序列的语义）。
     */
    private void feedLoop(List<AggTrade> history) {
        log.info("replay feed started: {} trades (timeScale={}x, tickStep={}s real)",
                history.size(), timeScale, tickIntervalMs * timeScale / 1000);
        long stepRealMs = tickIntervalMs * timeScale;
        long accRealMs = 0;
        long prevTime = history.getFirst().timeMs();
        for (int i = 0; i < history.size(); i++) {
            AggTrade trade = history.get(i);
            onTrade(trade);
            accRealMs += trade.timeMs() - prevTime;
            prevTime = trade.timeMs();
            while (accRealMs >= stepRealMs) {
                publishBook(trade.price());
                accRealMs -= stepRealMs;
            }
            if (i < history.size() - 1) {
                long delta = (history.get(i + 1).timeMs() - trade.timeMs() + timeScale - 1) / timeScale;
                sleepQuietly(Math.clamp(delta, 0, MAX_STEP_SLEEP_MS));
            }
        }
        publishBook(history.getLast().price());
        finished.set(true);
        log.info("replay finished: {} trades replayed", history.size());
    }

    private void onTrade(AggTrade trade) {
        synchronized (volumeLock) {
            pendingVolume = pendingVolume.add(trade.qty());
        }
        lastUpdateTime = System.currentTimeMillis();
        TradeTick tick = new TradeTick(trade.price(), trade.qty());
        synchronized (tradeListeners) {
            tradeListeners.forEach(l -> l.accept(tick));
        }
        if (initialData.getCount() > 0) {
            initialData.countDown();
        }
    }

    private void publishBook(BigDecimal price) {
        bookRef.set(syntheticBook(price, spreadPct));
        priceSeries.add(price);
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static OrderBook emptyBook() {
        return new OrderBook(List.of(), List.of(), 0);
    }
}
