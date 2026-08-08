package com.reaper.account;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicReference;

import com.reaper.config.ReaperProperties;

/**
 * 账户状态：BTC/USDT 可用余额、净值、仓位 p、回撤。
 * 只由平衡线程单写者更新（原版闭包共享变量的显式化），
 * 趋势循环通过不可变快照读取，天然无锁。
 */
public final class AccountState {

    /** 不可变快照（base/quote 资产，如 BTC/SNDKB 与 USDT） */
    public record Snapshot(
            BigDecimal base,
            BigDecimal quote,
            BigDecimal price,
            BigDecimal p,
            BigDecimal netValue,
            BigDecimal drawdown
    ) {
    }

    private final AtomicReference<Snapshot> current;
    private final BigDecimal maxDrawdownPct;
    private BigDecimal highWater = BigDecimal.ZERO;

    public AccountState(ReaperProperties props) {
        this.maxDrawdownPct = props.risk().maxDrawdownPct();
        this.current = new AtomicReference<>(new Snapshot(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    /** p = base*price / (base*price + quote)，原版公式 */
    public synchronized void update(BigDecimal base, BigDecimal quote, BigDecimal price) {
        BigDecimal net = base.multiply(price).add(quote);
        if (net.signum() > 0 && net.compareTo(highWater) > 0) {
            highWater = net;
        }
        BigDecimal drawdown = highWater.signum() > 0
                ? BigDecimal.ONE.subtract(net.divide(highWater, 8, RoundingMode.HALF_UP))
                : BigDecimal.ZERO;
        BigDecimal p = net.signum() > 0
                ? base.multiply(price).divide(net, 8, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        current.set(new Snapshot(base, quote, price, p, net, drawdown));
    }

    public Snapshot get() {
        return current.get();
    }

    /** 净值回撤熔断（超出阈值后停止所有交易） */
    public boolean halted() {
        return current.get().drawdown().compareTo(maxDrawdownPct) >= 0;
    }
}
