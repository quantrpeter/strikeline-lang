// GridTrader.sl - StrikeLine Strategy
// Adaptive spacing grid execution

strategy "Grid Trader" {
    input int    fastPeriod = 5;
    input int    slowPeriod = 15;
    input double lotSize    = 5;

    onTick() {
        if (openOrders() < 6) {
            buy(lotSize, 75, 25);
        }
    }
}
