package com.reaper.market;

/** 行情源抽象：纸面撮合与策略循环都从这里取最新盘口 */
public interface BookSource {

    OrderBook latestBook();
}
