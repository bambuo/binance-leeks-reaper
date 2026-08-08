package com.reaper.config;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import com.reaper.account.AccountState;
import com.reaper.exchange.BinanceExchange;
import com.reaper.exchange.Exchange;
import com.reaper.exchange.OrderManager;
import com.reaper.exchange.PaperExchange;
import com.reaper.market.MarketDataService;
import com.reaper.market.MarketFeed;
import com.reaper.market.ReplayMarketFeed;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.databind.ObjectMapper;

/**
 * Bean 装配：模式切换只发生在 Exchange 这一个 bean 上，
 * 策略/风控/订单管理对 live/paper 完全无感。
 */
@Configuration
public class ReaperConfig {

    /** 行情断线重连调度器（独立线程） */
    @Bean
    public ScheduledExecutorService marketScheduler() {
        return Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "market-reconnect"));
    }

    @Bean
    public MarketFeed marketFeed(ObjectMapper mapper, ReaperProperties props,
                                 ScheduledExecutorService marketScheduler) {
        return props.mode() == ReaperProperties.Mode.REPLAY
                ? new ReplayMarketFeed(mapper, props)
                : new MarketDataService(mapper, props, marketScheduler);
    }

    /** 交易执行器：默认单线程池 3，对应原版三线程（主循环/平衡/清扫）互不阻塞 */
    @Bean(name = "taskScheduler")
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("reaper-");
        return scheduler;
    }

    @Bean
    public Exchange exchange(ObjectMapper mapper, ReaperProperties props, MarketFeed marketFeed) {
        return props.mode() == ReaperProperties.Mode.LIVE
                ? new BinanceExchange(mapper, props)
                : new PaperExchange(props, marketFeed);
    }

    @Bean
    public OrderManager orderManager(MarketFeed marketFeed, ReaperProperties props) {
        return new OrderManager(marketFeed, props);
    }

    @Bean
    public AccountState accountState(ReaperProperties props) {
        return new AccountState(props);
    }
}
