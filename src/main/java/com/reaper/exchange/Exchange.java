package com.reaper.exchange;

import java.math.BigDecimal;
import java.util.List;

/**
 * 交易所抽象：live（Binance REST）与 paper（本地模拟撮合）双实现。
 * 策略/风控/订单管理只依赖该接口，切换模式只换 bean。
 */
public interface Exchange {

    enum Side {
        BUY, SELL
    }

    enum OrderStatus {
        NEW, PARTIALLY_FILLED, FILLED, CANCELLED, PENDING_CANCEL, UNKNOWN
    }

    /** 账户可用余额（base = 基础资产如 BTC/SNDKB, quote = 计价资产如 USDT） */
    record AccountInfo(BigDecimal freeBase, BigDecimal freeQuote) {
    }

    /** 订单结果：状态 + 已成交量 */
    record OrderResult(String orderId, OrderStatus status, BigDecimal dealAmount) {
    }

    /** 未完成订单（清扫线程用） */
    record OpenOrder(String orderId, long placedAt) {
    }

    String name();

    AccountInfo fetchAccount();

    OrderResult placeLimit(Side side, BigDecimal price, BigDecimal qty);

    OrderResult cancel(String orderId);

    OrderResult fetchOrder(String orderId);

    List<OpenOrder> openOrders();
}
