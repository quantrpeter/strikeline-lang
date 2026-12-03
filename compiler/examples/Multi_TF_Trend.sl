// Multi_TF_Trend.sl - higher-timeframe regime filter with typed inputs, state and risk limits

strategy "Multi-TF Trend" (timeframe = 5m, capital = 100_000d, currency = "USD") {
    const double TRADING_DAYS = 252.0;

    input int     rsiPeriod = 14     [min: 2, max: 50, step: 1, label: "RSI Period"];
    input int     trendLen  = 200    [min: 50, max: 400, step: 25];
    input decimal riskPct   = 0.01d  [min: 0.002d, max: 0.05d, step: 0.002d];

    var dailyClose = barSeries(@AAPL, 1d).close;
    var dailySma   = SMA(dailyClose, trendLen);
    var vixClose   = barSeries(@VIX, 1h).close;

    state int        consecutiveLosses = 0;
    state timestamp? lastEntryTime     = null;

    risk {
        maxDailyLoss       = 2_500d;
        maxDrawdownPct     = 0.12;
        maxOrdersPerMinute = 30;
        allowExtendedHours = false;
    }

    fn annualize(double dailyVol) -> double {
        return dailyVol * sqrt(TRADING_DAYS);
    }

    onBar() {
        bool bullRegime = close > dailySma and vixClose < 25.0;
        if (bullRegime and RSI(close, rsiPeriod) < 30.0 and consecutiveLosses < 3) {
            buy(qty: 50);
            lastEntryTime = barTime;
        }
    }

    onOrderUpdate(OrderEvent ev) {
        if (ev.realizedPnl < 0d) {
            consecutiveLosses += 1;
        } else {
            consecutiveLosses = 0;
        }
    }
}
