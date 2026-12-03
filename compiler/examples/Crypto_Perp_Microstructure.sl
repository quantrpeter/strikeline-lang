// Crypto_Perp_Microstructure.sl — 24/7 perpetual futures with L2 book & ONNX signal
import std::ml;

strategy "BTC Perp Book + Funding" (
    symbols   = [@BTC-PERP],
    timeframe = 1m,
    capital   = 50_000d,
    currency  = "USDT"
) {
    input double  imbalanceThreshold = 0.62 [min: 0.52, max: 0.80, step: 0.02];
    input decimal orderNotional      = 2_500d;

    const ml::Model microModel = ml::load("models/btc_l2_edge.onnx");
    var atr = ATR(14);

    risk {
        maxPositionNotional = 10_000d;
        maxDailyLoss        = 1_200d;
        maxOrdersPerMinute  = 20;
    }

    onOrderBook(OrderBook book) {
        decimal bidVol5 = book.sumBidSize(levels: 5);
        decimal askVol5 = book.sumAskSize(levels: 5);
        double  imb     = double(bidVol5 / (bidVol5 + askVol5));
        double  funding = perp.fundingRate(@BTC-PERP);

        double edgeScore = microModel.predictScalar([imb, funding, double(book.spreadBps())]);

        if (positionSide(@BTC-PERP) == FLAT and imb > imbalanceThreshold and funding <= 0.0001 and edgeScore > 0.65) {
            decimal qty = roundToStep(orderNotional / book.bestBid(), instrument(@BTC-PERP).qtyStep);
            submitBracket({
                symbol: @BTC-PERP,
                side: BUY,
                qty: qty,
                type: LIMIT,
                postOnly: true,
                limitPrice: book.bestBid(),
                stopLoss:   { type: STOP,  stopPrice: book.bestBid() - decimal(atr * 1.5) },
                takeProfit: { type: LIMIT, limitPrice: book.bestBid() + decimal(atr * 2.5) },
            });
        }
    }
}
