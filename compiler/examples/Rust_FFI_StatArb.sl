// Rust_FFI_StatArb.sl — zero-copy calls into a native Rust/C++ library and a cached Python research bridge
#[link(library = "eigen_alpha")]
extern "C" {
    #[deterministic]
    fn fast_ou_halflife(spread: slice<double>, dt: double) -> double;

    #[deterministic]
    fn optimize_basket_qp(
        expected_returns: slice<double>,
        cov_matrix: slice<double>,
        n_assets: int,
        risk_aversion: double,
        out_weights: mut_slice<double>
    ) -> int;
}

#[impure, cache_replay = true]
extern "python" from "research.regime_hmm" {
    fn detect_regime(returns: slice<double>, n_states: int) -> int;
}

strategy "Rust FFI StatArb" {
    var spread = log(close) - log(barSeries(@MSFT, 1m).close);

    onBar() {
        double hl = fast_ou_halflife(spread.window(240), 1.0 / 390.0);
        int regime = detect_regime(spread.window(500), 2);
        if (hl > 1.0 and hl < 30.0 and regime == 0) {
            buy(qty: 100);
        }
    }
}
