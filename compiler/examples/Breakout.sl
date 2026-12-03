// Breakout.sl - StrikeLine Strategy
// Donchian channel breakout strategy

strategy "Channel Breakout" {
    input int    fastPeriod = 8;
    input int    slowPeriod = 20;
    input double lotSize    = 15;

    var upper = Highest(high, slowPeriod);
    var lower = Lowest(low, slowPeriod);

    onBar() {
        if (close > upper[1]) {
            closePosition(SELL);
            buy(lotSize, 40, 80);
        }
        else if (close < lower[1]) {
            closePosition(BUY);
            sell(lotSize, 40, 80);
        }
    }
}
