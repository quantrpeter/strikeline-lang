// MeanReversion.sl - StrikeLine Strategy
// RSI + moving average mean reversion

strategy "Mean Reversion" {
    input int    fastPeriod = 6;
    input int    slowPeriod = 21;
    input double lotSize    = 10;

    var rsiVal = RSI(close, 14);

    onBar() {
        if (rsiVal < 30) {
            buy(lotSize, 35, 65);
        } else if (rsiVal > 70) {
            sell(lotSize, 35, 65);
        }
    }
}
