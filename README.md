# 韭菜收割机 · Binance 现代版

原版 [OKCoin韭菜收割机](https://github.com/richox/okcoin-leeks-reaper)（2016 年 Groovy 高频交易脚本）的现代重构：
**Java 25 + Spring Boot 4 + Binance 现货**，保留原版双策略（趋势 + 平衡），适配现代交易所的手续费与 API。

原版脚本保留在 [`legacy/`](legacy/trading_okcoin.groovy) 供对照。

## 策略（与原版一致）

1. **趋势策略**：价格突破前 5 个 tick 的最高/最低价（> burst 阈值）时全仓跟进下单（追涨杀跌），
   下单后 200ms 撤单、按成交额衰减续追（原版 0.98/0.01 衰减循环）。
2. **平衡策略**：BTC 仓位占比 p 偏离 50% 死区（±2%）时，在盘口最优价附近挂 3 档 0.001 BTC 小单，
   400ms 后全部撤掉——只吃立刻成交的部分，收益落袋、不吃鱼尾。

### 与原版的关键差异（重要）

| 原版 (2016 OKCoin) | 现代版 (Binance) |
|---|---|
| 融资融币杠杆，仓位 50% 时净资产不随价格波动 | **现货 50/50**：无杠杆，"涨跌都赚"降级为双向低买高卖 |
| 零手续费，burst 阈值 0.005% | 0.1% 单边费率，burst 默认 **0.3%**（覆盖往返成本），并带手续费守卫 |
| 280ms REST 轮询 | WebSocket（depth20@100ms + aggTrade），断线指数退避重连 |
| 闭包共享可变变量 | 显式状态机 + 单写者线程（AccountState） |
| 无风控 | 9 重阻尼 + 手续费守卫 + 价差守卫 + 仓位漂移守卫 + 回撤熔断 |

## 快速开始

要求：JDK 25、Maven 3.9+。

```bash
# 构建 + 全部单测
mvn verify

# 纸面交易（默认）：连接 Binance 真实行情，模拟撮合，零资金风险
mvn spring-boot:run -Dspring-boot.run.profiles=paper

# 回放模式：拉取最近 24h 历史成交，200x 快进重放，几分钟内密集触发趋势策略观察执行
mvn spring-boot:run -Dspring-boot.run.profiles=replay

# 实盘：需要 API key（只允许现货权限，切勿开启提现权限）
export BINANCE_API_KEY=your_key
export BINANCE_API_SECRET=your_secret
mvn spring-boot:run -Dspring-boot.run.profiles=live
```

纸面模式日志示例（启动后平衡策略自动把仓位拉回 50%）：

```
tick: 64994.32, net: 16499.43, p: 0.3939 - 0.1000/10000.00, v: 0.000, dd: 0.0000
balance rebalance done: p=0.40179217 -> planned 3 orders
tick: 64994.32, net: 16497.94, p: 0.4845 - 0.1230/8505.13, v: 0.001, dd: 0.0001
```

### 回放模式（观察策略执行）

静止行情下趋势策略（需 0.3% 突破）可能几小时不触发。回放模式从 Binance 拉取历史
aggTrades（免费公开接口），按真实成交间隔 ×`time-scale` 快进重放——策略代码零改动，
几分钟内即可看到完整执行链：

```
TRADING: -- price: 64957.59, amount: 0.100, dealAmount: 0.000, status: CANCELLED
TRADING: -- price: 64957.59, amount: 0.098, dealAmount: 0.000, status: CANCELLED   ← 每轮 (amount-0.0001)*0.98 衰减
TRADING: -- price: 64952.89, amount: 0.056, dealAmount: 0.056, status: FILLED     ← 价格背离后提单价下移
TREND DONE SELL: requested 0.100000 BTC, filled 0.056068 BTC in 6 rounds
REPLAY COMPLETE: final net=16493.44, p=0.3150, btc=0.0799, usdt=11298.52 - Ctrl+C to exit
```

关键参数（`application-replay.yml` / `reaper.replay.*`）：

| 参数 | 默认 | 说明 |
|---|---|---|
| `reaper.replay.hours` | `6` | 回放窗口（最近 N 小时） |
| `reaper.replay.time-scale` | `100` | 加速倍数（100x ≈ 6h 播 3.6 分钟） |
| `reaper.replay.spread-pct` | `0.0002` | 合成盘口价差（历史数据无真实盘口） |
| `reaper.replay.start-time-ms` | 空 | 指定回放起点（默认 now - hours） |

注意：历史数据无盘口，回放用成交价 ± spread 合成盘口，报价/价差守卫为近似行为；
价格序列每 tick 步进 = `tick.interval-ms × time-scale` 的真实行情时间。

## 配置

全部参数在 [`src/main/resources/application.yml`](src/main/resources/application.yml)（`reaper.*` 段），
要点：

| 参数 | 默认 | 说明 |
|---|---|---|
| `reaper.mode` | `paper` | `paper` 纸面 / `live` 实盘 |
| `reaper.symbol` | `SNDKBUSDT` | 交易对（资产量参数自动适配） |
| `reaper.tick.interval-ms` | `280` | 策略 tick 间隔（原版值） |
| `reaper.trend.burst-threshold-pct` | `0.003` | 突破阈值（0.3%，低于手续费会亏） |
| `reaper.trend.fee-guard-multiplier` | `1.2` | 手续费守卫倍数 |
| `reaper.fees.maker` / `taker` | `0.001` | 手续费率（**仅纸面模式与实盘兜底用**） |
| `reaper.account.paper.initial-quote` | `10000` | **纸面初始资产（只配这一个）**，base 按价格自动推导 |
| `reaper.balance.target` / `deadband` | `0.5` / `0.02` | 50% 平衡死区 |
| `reaper.order.hold-ms` / `decay` | `200` / `0.98` | 挂撤节奏与衰减（原版值） |
| `reaper.risk.max-drawdown-pct` | `0.15` | 净值回撤 15% 熔断 |
| 下单量类参数 | 见下 | **全部为账户 quote 资产的比例** |

### 下单量与账户规模解耦

所有 base 资产数量由 **`quote 资产 × 配置比例 ÷ 当前价格`** 自动推导
（`strategy/Sizing.java`），因此 **初始金额 100 USDT 或 100000 USDT 共用同一套参数**：

| 参数 | 默认 | 语义（@10000 USDT 账户） |
|---|---|---|
| `trend.min-trade-quote-ratio` | `0.01` | 最小下单 = 1%（100 USDT） |
| `trend.volume-threshold-quote` | `30000` | 成交量阻尼阈值（行情属性，与账户无关） |
| `balance.order-size-quote-ratio` | `0.06` | 平衡小单 = 6%（600 USDT） |
| `order.round-penalty-quote-ratio` | `0.0005` | 结算循环每轮扣除 = 0.05%（5 USDT） |
| `risk.max-trade-quote-ratio` | `0.6` | 单 tick 上限 = 60%（6000 USDT） |

纸面初始资产也只配 `initial-quote`，base 数量按当前价格与目标仓位自动推导
（100 USDT → 自动 `0.0824 SNDKB + 100 USDT`，p=50% 起步）。

**交易所精度保护**：启动时从公开 `exchangeInfo` 拉取该交易对的
LOT_SIZE（minQty/stepSize）与 tickSize——小账户（如 10 USDT）按比例换算出的
最小下单量若低于交易所最小值，自动抬升并对齐，实盘不会被 -1111 精度错误拒绝。
启动日志可见：`symbol spec: minQty=0.00010000, stepSize=0.00010000, tickSize=0.01000000`。

## 架构

```
src/main/java/com/reaper/
├── ReaperBot.java            编排：主 tick 循环 + 平衡线程 + 旧单清扫（三线程）
├── config/                   类型化配置（record）+ bean 装配
├── market/                   MarketFeed 接口：实时 WS / 历史回放 双实现 + 盘口/序列/成交量
├── exchange/                 Exchange 接口 + 纸面/实盘双实现 + 订单结算循环
├── strategy/                 趋势 / 平衡（纯函数）+ RiskManager（阻尼与守卫）
└── account/                  账户状态快照（p、净值、回撤）
```

模式切换只发生在 `MarketFeed` 与 `Exchange` 两个 bean 上：实时模式走 Binance WS/REST，
回放模式走历史数据快进，纸面模式用本地撮合（挂单按盘口与成交流撮合、按 maker 费率扣
手续费），实盘模式走 Binance 官方连接器（HMAC 签名）——策略与风控代码完全一致，
无第二套逻辑。

### 手续费率自动校准

实盘启动时调用 `GET /api/v3/account/commission` 查询**实际费率**（已含 VIP 等级与
BNB 折扣，实际值 = standard + special + tax），直接喂给手续费守卫；查询失败时回退
`reaper.fees.*` 配置值并打警告日志。启动日志可见：

```
live commission rates: maker=0.00075000, taker=0.00075000
```

## 风险声明

- 本程序为量化策略学习/研究用途，**不构成投资建议**。加密货币波动剧烈，可能损失全部本金。
- 实盘前请：① 用纸面模式充分观察；② 使用**仅现货交易权限**、无提现权限的 API key；
  ③ 从小额开始；④ 自行核对手续费率（`reaper.fees.*`，BNB 折扣/等级费率需自行修改）。
- 历史业绩（6000 → 250000）来自 2016 年零费率 + 配资环境的特殊条件，**不代表现代市场表现**。

## 致谢

原版作者 richox：[okcoin-leeks-reaper](https://github.com/richox/okcoin-leeks-reaper)
Binance 官方连接器：[binance-connector-java](https://github.com/binance/binance-connector-java)
