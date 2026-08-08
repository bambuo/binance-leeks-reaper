package com.reaper;

import java.math.BigDecimal;

import com.reaper.config.ReaperProperties;
import com.reaper.config.ReaperProperties.Account;
import com.reaper.config.ReaperProperties.Account.Paper;
import com.reaper.config.ReaperProperties.Balance;
import com.reaper.config.ReaperProperties.Fees;
import com.reaper.config.ReaperProperties.Mode;
import com.reaper.config.ReaperProperties.Order;
import com.reaper.config.ReaperProperties.Risk;
import com.reaper.config.ReaperProperties.Sweeper;
import com.reaper.config.ReaperProperties.Tick;
import com.reaper.config.ReaperProperties.Trend;

/** 测试用默认配置（与 application.yml 对齐），需要改动时用 record 构造器复制 */
public final class TestConfigs {

    private TestConfigs() {
    }

    public static ReaperProperties defaultProps() {
        return new ReaperProperties(
                Mode.PAPER, "BTCUSDT",
                new Tick(280, 15),
                new Fees(new BigDecimal("0.001"), new BigDecimal("0.001")),
                new Trend(new BigDecimal("0.003"), new BigDecimal("0.01"), 3,
                        new BigDecimal("0.99"), new BigDecimal("1.2"), new BigDecimal("30000")),
                new Balance(new BigDecimal("0.5"), new BigDecimal("0.02"), new BigDecimal("0.06"),
                        3, new BigDecimal("0.01"), 400),
                new Order(200, new BigDecimal("0.98"), new BigDecimal("0.0005"),
                        new BigDecimal("0.99"), new BigDecimal("0.1"),
                        new BigDecimal("0.618"), new BigDecimal("0.01")),
                new Risk(new BigDecimal("0.6"), new BigDecimal("0.15"),
                        new BigDecimal("0.0001"), new BigDecimal("0.05")),
                new Sweeper(60_000, 10_000),
                new Account("", "", new Paper(new BigDecimal("10000"))),
                new ReaperProperties.Replay(6, 100, null, new BigDecimal("0.0002")));
    }

    public static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }
}
