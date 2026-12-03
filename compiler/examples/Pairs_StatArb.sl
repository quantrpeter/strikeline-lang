// Pairs_StatArb.sl — Market-neutral QQQ / SPY intraday stat-arb
import std::stats::{olsBeta, zscore};

strategy "Tech Index StatArb" (
    symbols   = [@QQQ, @SPY],
    timeframe = 5m,
    capital   = 250_000d
) {
    input int     lookback    = 120  [min: 40, max: 360, step: 20];
    input double  entryZ      = 2.2  [min: 1.5, max: 3.5, step: 0.1];
    input double  exitZ       = 0.3  [min: 0.0, max: 1.0, step: 0.1];
    input decimal legNotional = 50_000d;

    var qqq = double(barSeries(@QQQ, 5m).close);
    var spy = double(barSeries(@SPY, 5m).close);

    var hedgeRatio = olsBeta(qqq, spy, lookback);
    var spread     = qqq - hedgeRatio * spy;
    var z          = zscore(spread, lookback);

    risk {
        maxDailyLoss       = 3_000d;
        maxGrossExposure   = 1.5;
        allowExtendedHours = false;
    }

    onBar() {
        if (!session.isRegularHours(@QQQ)) {
            return;
        }

        decimal qqqQty = floor(legNotional / barSeries(@QQQ, 5m).close);
        decimal spyQty = floor((legNotional * decimal(hedgeRatio)) / barSeries(@SPY, 5m).close);

        if (positionSide(@QQQ) == FLAT) {
            if (z > entryZ) {
                submitOrder({ symbol: @QQQ, side: SELL, qty: qqqQty, type: MARKET });
                submitOrder({ symbol: @SPY, side: BUY,  qty: spyQty, type: MARKET });
            } else if (z < -entryZ) {
                submitOrder({ symbol: @QQQ, side: BUY,  qty: qqqQty, type: MARKET });
                submitOrder({ symbol: @SPY, side: SELL, qty: spyQty, type: MARKET });
            }
        } else if (abs(z) <= exitZ) {
            closeAll();
        }
    }

    onSchedule(everyDay("15:58", tz: "America/New_York")) {
        closeAll(reason: "EOD flat");
    }
}
