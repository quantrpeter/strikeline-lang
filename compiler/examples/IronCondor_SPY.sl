// IronCondor_SPY.sl — Multi-leg options strategy using native chain & Greeks
import std::stats::percentileRank;

strategy "SPY IV Rank Iron Condor" (
    symbols   = [@SPY],
    timeframe = 1h,
    capital   = 100_000d
) {
    input int     targetDte     = 35   [min: 21, max: 60, step: 7];
    input double  shortDelta    = 0.16 [min: 0.10, max: 0.25, step: 0.02];
    input decimal wingWidth     = 5.0d;
    input double  minIvRank     = 55.0;
    input double  profitTakePct = 0.50;

    state ComboPosition? activeCondor = null;

    risk {
        maxDailyLoss     = 2_000d;
        maxDrawdownPct   = 0.10;
        maxOpenOrders    = 4;
    }

    onSchedule(everyDay("10:15", tz: "America/New_York")) {
        if (activeCondor != null) {
            if (activeCondor.unrealizedPct() >= profitTakePct or activeCondor.minDte() <= 7) {
                closeCombo(activeCondor);
                activeCondor = null;
            }
            return;
        }

        double ivRank = optionMetrics(@SPY).ivRank252;
        if (ivRank < minIvRank) {
            return;
        }

        var chain = optionChain(@SPY)
            .nearestExpiration(days: targetDte)
            .minOpenInterest(500);

        OptionContract? shortPut  = chain.puts().nearestAbsDelta(shortDelta);
        OptionContract? shortCall = chain.calls().nearestAbsDelta(shortDelta);

        if (shortPut == null or shortCall == null) {
            return;
        }

        OptionContract? longPut  = chain.puts().atStrike(shortPut.strike - wingWidth);
        OptionContract? longCall = chain.calls().atStrike(shortCall.strike + wingWidth);

        if (longPut != null and longCall != null) {
            decimal midCredit = (shortPut.mid + shortCall.mid) - (longPut.mid + longCall.mid);
            activeCondor = submitCombo({
                legs: [
                    { contract: longPut,   side: BUY,  ratio: 1 },
                    { contract: shortPut,  side: SELL, ratio: 1 },
                    { contract: shortCall, side: SELL, ratio: 1 },
                    { contract: longCall,  side: BUY,  ratio: 1 },
                ],
                qty: 2,
                type: LIMIT,
                netCredit: midCredit - 0.03d,
                tif: DAY,
            });
        }
    }
}
