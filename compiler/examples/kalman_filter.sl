// kalman_filter.sl — reusable StrikeLine library
library "quant/kalman"

export struct KalmanState {
    double estimate;
    double errorCov;
}

export fn updateKalman(KalmanState prev, double measurement, double q, double r) -> KalmanState {
    double predCov = prev.errorCov + q;
    double gain    = predCov / (predCov + r);
    return KalmanState {
        estimate: prev.estimate + gain * (measurement - prev.estimate),
        errorCov: (1.0 - gain) * predCov,
    };
}
