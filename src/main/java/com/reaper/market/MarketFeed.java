package com.reaper.market;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * 行情源抽象：实时 WS（{@link MarketDataService}）与历史回放（{@link ReplayMarketFeed}）双实现。
 * 策略/订单管理只依赖该接口，回放模式用于确定性观察策略执行路径。
 */
public interface MarketFeed extends BookSource, AutoCloseable {

    /** 一次聚合成交 */
    record TradeTick(BigDecimal price, BigDecimal qty) {
    }

    /** 建立行情连接（幂等） */
    void start();

    /** 阻塞等待首批行情数据 */
    boolean awaitInitialData(Duration timeout);

    /** 盘口（>=3 档）与价格序列是否已就绪 */
    boolean ready();

    PriceSeries priceSeries();

    /** 当前平滑成交量（最近一次 pumpVolume 的结果） */
    BigDecimal volume();

    /** tick 时调用：把本 tick 内的新成交量并入 EWMA */
    BigDecimal pumpVolume();

    /** 订阅成交流（纸面撮合用），在 feed 线程上同步回调 */
    void addTradeListener(Consumer<TradeTick> listener);

    /** 最近一次行情更新时间（清扫线程判断新鲜度用） */
    long lastUpdateTime();

    /** 数据源是否已播完（仅回放模式有意义，实时模式恒 false） */
    default boolean isFinished() {
        return false;
    }
}
