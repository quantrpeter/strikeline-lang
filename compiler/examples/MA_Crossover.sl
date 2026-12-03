// MA_Crossover.sl - StrikeLine Strategy
// A moving average crossover trading strategy

strategy "MA Crossover" {
    // User-configurable inputs
    input int    fastPeriod = 10;
    input int    slowPeriod = 30;
    input double lotSize    = 10;
    input int    stopLossPips = 50;
    input int    takeProfitPips = 100;

    var maFast = SMA(close, fastPeriod);
    var maSlow = SMA(close, slowPeriod);

    onTick() {
        // Entry: MA crossover
        if (crossOver(maFast, maSlow)) {
            closePosition(SELL);
            buy(lotSize, stopLossPips, takeProfitPips);
        }
        else if (crossUnder(maFast, maSlow)) {
            closePosition(BUY);
            sell(lotSize, stopLossPips, takeProfitPips);
        }
    }
}
