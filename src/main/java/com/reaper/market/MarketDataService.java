package com.reaper.market;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.binance.connector.client.impl.SpotClientImpl;
import com.binance.connector.client.impl.WebSocketStreamClientImpl;
import com.binance.connector.client.enums.DefaultUrls;
import com.reaper.config.ReaperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.reaper.market.MarketFeed.TradeTick;

/**
 * 行情服务：Binance 公开 WebSocket 流（diff depth 100ms + aggTrade）。
 * <ul>
 *   <li>维护 20 档盘口（REST 快照 + 增量更新，U/u 缺口自动重同步）</li>
 *   <li>滚动 15-tick 价格序列（深度加权中价）</li>
 *   <li>成交量 EWMA（原版 0.7/0.3 平滑，tick 时 pump）</li>
 *   <li>断线指数退避重连，重连后 REST 快照校准</li>
 * </ul>
 * 纸面撮合通过 {@link #onTrade} 订阅成交流。
 */
public final class MarketDataService implements MarketFeed {

    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);
    private static final int DEPTH_LEVELS = 20;
    private static final long BACKOFF_BASE_MS = 1000;
    private static final long BACKOFF_MAX_MS = 30_000;

    private final ObjectMapper mapper;
    private final String symbol;
    private final String symbolLower;
    private final int priceWindow;
    private final String wsUrl;
    private final String restBaseUrl;

    private final PriceSeries priceSeries;
    private final TreeMap<BigDecimal, BigDecimal> bidMap = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<BigDecimal, BigDecimal> askMap = new TreeMap<>();
    private final AtomicReference<OrderBook> bookRef = new AtomicReference<>(emptyBook());

    private final Object volumeLock = new Object();
    private BigDecimal pendingVolume = BigDecimal.ZERO;
    private BigDecimal volume = BigDecimal.ZERO;
    private long lastAggId = -1;

    private final List<Consumer<TradeTick>> tradeListeners = new ArrayList<>();
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final CountDownLatch initialData = new CountDownLatch(2);
    private final ScheduledExecutorService scheduler;

    private volatile WebSocketStreamClientImpl wsClient;
    private volatile int depthStreamId = -1;
    private volatile int aggTradeStreamId = -1;
    private long lastU = -1;

    public MarketDataService(ObjectMapper mapper, ReaperProperties props, ScheduledExecutorService scheduler) {
        this.mapper = mapper;
        this.symbol = props.symbol();
        this.symbolLower = symbol.toLowerCase();
        this.priceWindow = props.tick().priceWindow();
        this.wsUrl = DefaultUrls.MARKET_WS_URL;
        this.restBaseUrl = DefaultUrls.PROD_URL;
        this.priceSeries = new PriceSeries(priceWindow);
        this.scheduler = scheduler;
    }

    /** 建立 WS 连接（幂等） */
    public synchronized void start() {
        if (connected.get() || stopping.get()) {
            return;
        }
        log.info("connecting market streams for {} (depth{}/100ms + aggTrade)", symbol, DEPTH_LEVELS);
        wsClient = new WebSocketStreamClientImpl(wsUrl);
        // partialDepthStream(symbol, levels, intervalMs, ...) -> btcusdt@depth20@100ms
        // 注意: diffDepthStream 的第二参数是更新间隔而非档位, 用 partialDepth 才能指定档位
        depthStreamId = wsClient.partialDepthStream(symbolLower, DEPTH_LEVELS, 100,
                conn -> log.info("depth stream opened"),
                this::onDepthUpdate,
                (code, reason) -> log.warn("depth stream closing: {} {}", code, reason),
                (code, reason) -> scheduleReconnect("depth stream closed: " + code + " " + reason),
                (t, r) -> scheduleReconnect("depth stream failure: " + t));
        aggTradeStreamId = wsClient.aggTradeStream(symbolLower,
                conn -> log.info("aggTrade stream opened"),
                this::onAggTrade,
                (code, reason) -> log.warn("aggTrade stream closing: {} {}", code, reason),
                (code, reason) -> scheduleReconnect("aggTrade stream closed: " + code + " " + reason),
                (t, r) -> scheduleReconnect("aggTrade stream failure: " + t));
        connected.set(true);
    }

    /** 阻塞等待首批深度与成交数据（启动时校准用） */
    public boolean awaitInitialData(Duration timeout) {
        try {
            return initialData.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public boolean ready() {
        return bookRef.get().hasTopLevels(3) && priceSeries.isFull();
    }

    public PriceSeries priceSeries() {
        return priceSeries;
    }

    @Override
    public OrderBook latestBook() {
        return bookRef.get();
    }

    /** 当前平滑成交量（最近一次 pump 的结果） */
    public BigDecimal volume() {
        synchronized (volumeLock) {
            return volume;
        }
    }

    /**
     * tick 时调用：把本 tick 内的新成交量并入 EWMA（原版 0.7*vol + 0.3*newVol）。
     */
    public BigDecimal pumpVolume() {
        synchronized (volumeLock) {
            BigDecimal newVol = pendingVolume;
            pendingVolume = BigDecimal.ZERO;
            volume = volume.multiply(new BigDecimal("0.7"))
                    .add(newVol.multiply(new BigDecimal("0.3")));
            return volume;
        }
    }

    /** 订阅成交流（纸面撮合用），在 WS 回调线程上同步回调 */
    public void addTradeListener(Consumer<TradeTick> listener) {
        synchronized (tradeListeners) {
            tradeListeners.add(listener);
        }
    }

    /** 最新一条成交的时间（用于 sweeper 判断行情新鲜度，简单返回最近盘口时间戳） */
    public long lastUpdateTime() {
        return bookRef.get().timestamp();
    }

    @Override
    public void close() {
        stopping.set(true);
        if (wsClient != null) {
            wsClient.closeAllConnections();
        }
        scheduler.shutdownNow();
    }

    // ---- WS 回调 ----

    private void onDepthUpdate(String message) {
        try {
            JsonNode node = mapper.readTree(message);
            // partialDepth 流是完整快照 (bids/asks + lastUpdateId)，
            // diffDepth 流是增量 (b/a + u/U)，两种格式都兼容
            JsonNode bids = node.has("b") ? node.get("b") : node.get("bids");
            JsonNode asks = node.has("a") ? node.get("a") : node.get("asks");
            synchronized (this) {
                if (node.has("u") && node.has("U")) {
                    long u = node.get("u").asLong();
                    long U = node.get("U").asLong();
                    // 增量缺口：需要重新拉快照
                    if (lastU >= 0 && U > lastU + 1) {
                        log.warn("depth gap detected (lastU={}, U={}), resyncing", lastU, U);
                        resyncBook();
                        return;
                    }
                    applyDelta(bids, bidMap);
                    applyDelta(asks, askMap);
                    lastU = u;
                } else {
                    // 快照：直接覆盖
                    bidMap.clear();
                    askMap.clear();
                    applyDelta(bids, bidMap);
                    applyDelta(asks, askMap);
                    if (node.has("lastUpdateId")) {
                        lastU = node.get("lastUpdateId").asLong();
                    }
                }
                publishBook();
            }
        } catch (Exception e) {
            log.error("depth update parse error", e);
        }
    }

    private void onAggTrade(String message) {
        try {
            JsonNode node = mapper.readTree(message);
            long aggId = node.get("a").asLong();
            BigDecimal price = new BigDecimal(node.get("p").asString());
            BigDecimal qty = new BigDecimal(node.get("q").asString());
            synchronized (volumeLock) {
                if (lastAggId < 0 || aggId > lastAggId) {
                    pendingVolume = pendingVolume.add(qty);
                    lastAggId = aggId;
                }
            }
            TradeTick tick = new TradeTick(price, qty);
            synchronized (tradeListeners) {
                tradeListeners.forEach(l -> l.accept(tick));
            }
            initialData.countDown();
        } catch (Exception e) {
            log.error("aggTrade parse error", e);
        }
    }

    private void scheduleReconnect(String reason) {
        log.warn("{} - scheduling reconnect", reason);
        connected.set(false);
        if (stopping.get()) {
            return;
        }
        scheduleReconnectAttempt(0);
    }

    private void scheduleReconnectAttempt(int attempt) {
        long delay = Math.min(BACKOFF_BASE_MS << Math.min(attempt, 5), BACKOFF_MAX_MS);
        scheduler.schedule(() -> {
            if (stopping.get()) {
                return;
            }
            try {
                reconnect(attempt);
            } catch (Exception e) {
                log.error("reconnect failed", e);
                scheduleReconnectAttempt(attempt + 1);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private synchronized void reconnect(int attempt) {
        if (connected.get()) {
            return;
        }
        if (wsClient != null) {
            wsClient.closeAllConnections();
        }
        log.info("reconnecting (attempt {})", attempt + 1);
        resyncBook();
        start();
    }

    /** 从 REST 快照重建盘口 */
    private void resyncBook() {
        try {
            String json = new SpotClientImpl(restBaseUrl).createMarket().depth(
                    Map.of("symbol", symbol, "limit", DEPTH_LEVELS));
            JsonNode node = mapper.readTree(json);
            bidMap.clear();
            askMap.clear();
            applyDelta(node.get("bids"), bidMap);
            applyDelta(node.get("asks"), askMap);
            lastU = node.get("lastUpdateId").asLong();
            publishBook();
            log.info("order book resynced, bids={}, asks={}", bidMap.size(), askMap.size());
        } catch (Exception e) {
            log.error("order book resync failed", e);
        }
    }

    private static void applyDelta(JsonNode levels, TreeMap<BigDecimal, BigDecimal> map) {
        for (JsonNode level : levels) {
            BigDecimal price = new BigDecimal(level.get(0).asString());
            BigDecimal qty = new BigDecimal(level.get(1).asString());
            if (qty.signum() == 0) {
                map.remove(price);
            } else {
                map.put(price, qty);
            }
        }
    }

    private void publishBook() {
        List<OrderBook.Level> bids = new ArrayList<>(DEPTH_LEVELS);
        bidMap.forEach((price, qty) -> {
            if (bids.size() < DEPTH_LEVELS) {
                bids.add(new OrderBook.Level(price, qty));
            }
        });
        List<OrderBook.Level> asks = new ArrayList<>(DEPTH_LEVELS);
        askMap.forEach((price, qty) -> {
            if (asks.size() < DEPTH_LEVELS) {
                asks.add(new OrderBook.Level(price, qty));
            }
        });
        OrderBook book = new OrderBook(bids, asks, System.currentTimeMillis());
        bookRef.set(book);
        BigDecimal mid = book.deepMid();
        if (mid != null) {
            priceSeries.add(mid);
        }
        initialData.countDown();
    }

    private static OrderBook emptyBook() {
        return new OrderBook(List.of(), List.of(), 0);
    }
}
