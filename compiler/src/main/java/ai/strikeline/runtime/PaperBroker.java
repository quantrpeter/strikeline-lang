package ai.strikeline.runtime;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ai.strikeline.runtime.Values.SlEnum;
import ai.strikeline.runtime.Values.SlRecord;
import ai.strikeline.runtime.Values.SlSymbol;

/**
 * Simulated account for bar backtests. Each {@code buy}/{@code sell} opens a separate ticket (hedging, like
 * StrikeLine Studio) filled at the current bar's close. Stop-loss/take-profit levels are checked against the
 * next bars' high/low; when both are touched in one bar the stop is assumed to fill first.
 */
final class PaperBroker {

    /** Price units per pip for stop/target distances given in pips. */
    static final double PIP = 0.01;

    static final class Ticket {
        final long id;
        final boolean isLong;
        final double qty;
        final double entry;
        final Double stop;
        final Double target;

        Ticket(long id, boolean isLong, double qty, double entry, Double stop, Double target) {
            this.id = id;
            this.isLong = isLong;
            this.qty = qty;
            this.entry = entry;
            this.stop = stop;
            this.target = target;
        }

        double pnl(double price) {
            return (price - entry) * qty * (isLong ? 1 : -1);
        }
    }

    record Trade(long ticket, boolean isLong, double qty, double entry, double exit, double pnl, String reason) {
    }

    private final double capital;
    private SlSymbol symbol;
    private final List<Ticket> open = new ArrayList<>();
    private final List<Trade> closed = new ArrayList<>();
    private final List<SlRecord> events = new ArrayList<>();
    private long nextId = 1;
    private double realized;

    PaperBroker(double capital, SlSymbol symbol) {
        this.capital = capital;
        this.symbol = symbol;
    }

    void symbol(SlSymbol symbol) {
        this.symbol = symbol;
    }

    Ticket open(boolean isLong, double qty, Double stopPips, Double targetPips, Bar bar) {
        if (!(qty > 0)) {
            throw new SlRuntimeException("Order quantity must be positive, got " + Values.format(qty));
        }
        double price = bar.close();
        Double stop = stopPips != null && stopPips > 0 ? price + (isLong ? -1 : 1) * stopPips * PIP : null;
        Double target = targetPips != null && targetPips > 0 ? price + (isLong ? 1 : -1) * targetPips * PIP : null;
        Ticket ticket = new Ticket(nextId++, isLong, qty, price, stop, target);
        open.add(ticket);
        events.add(event(ticket, isLong, price, 0.0, "entry", bar.time()));
        return ticket;
    }

    /** Closes open tickets on one side ({@code null} = both); returns how many were closed. */
    int close(Boolean longs, Bar bar, String reason) {
        int count = 0;
        for (Ticket t : List.copyOf(open)) {
            if (longs == null || t.isLong == longs) {
                exit(t, bar.close(), reason, bar.time());
                count++;
            }
        }
        return count;
    }

    void onBar(Bar bar) {
        for (Ticket t : List.copyOf(open)) {
            boolean stopHit = t.stop != null && (t.isLong ? bar.low() <= t.stop : bar.high() >= t.stop);
            boolean targetHit = t.target != null && (t.isLong ? bar.high() >= t.target : bar.low() <= t.target);
            if (stopHit) {
                boolean gapped = t.isLong ? bar.open() < t.stop : bar.open() > t.stop;
                exit(t, gapped ? bar.open() : t.stop, "stop loss", bar.time());
            } else if (targetHit) {
                boolean gapped = t.isLong ? bar.open() > t.target : bar.open() < t.target;
                exit(t, gapped ? bar.open() : t.target, "take profit", bar.time());
            }
        }
    }

    private void exit(Ticket t, double price, String reason, Instant time) {
        open.remove(t);
        double pnl = t.pnl(price);
        realized += pnl;
        closed.add(new Trade(t.id, t.isLong, t.qty, t.entry, price, pnl, reason));
        events.add(event(t, !t.isLong, price, pnl, reason, time));
    }

    private SlRecord event(Ticket t, boolean buy, double price, double realizedPnl, String reason, Instant time) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("ticket", t.id);
        fields.put("symbol", symbol);
        fields.put("side", new SlEnum(buy ? "BUY" : "SELL"));
        fields.put("qty", t.qty);
        fields.put("price", price);
        fields.put("status", new SlEnum("FILLED"));
        fields.put("reason", reason);
        fields.put("realizedPnl", realizedPnl);
        fields.put("time", time);
        return new SlRecord("OrderEvent", fields);
    }

    List<SlRecord> drainEvents() {
        List<SlRecord> drained = List.copyOf(events);
        events.clear();
        return drained;
    }

    int openCount() {
        return open.size();
    }

    double netQty() {
        return open.stream().mapToDouble(t -> t.isLong ? t.qty : -t.qty).sum();
    }

    double unrealized(double price) {
        return open.stream().mapToDouble(t -> t.pnl(price)).sum();
    }

    SlRecord position(Bar bar) {
        double net = netQty();
        double gross = open.stream().mapToDouble(t -> t.qty).sum();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("symbol", symbol);
        fields.put("qty", net);
        fields.put("side", new SlEnum(net > 0 ? "LONG" : net < 0 ? "SHORT" : "FLAT"));
        fields.put("avgPrice", gross == 0 ? null : open.stream().mapToDouble(t -> t.entry * t.qty).sum() / gross);
        fields.put("unrealizedPnl", bar == null ? 0.0 : unrealized(bar.close()));
        fields.put("openTickets", (long) open.size());
        return new SlRecord("Position", fields);
    }

    double capital() {
        return capital;
    }

    double realized() {
        return realized;
    }

    List<Trade> trades() {
        return closed;
    }
}
