#include "Mastering.h"

#include <algorithm>
#include <cstdio>

#include "AudioWriters.h"

namespace phase {

// ------------------------------------------------------------ loudness ----

LoudnessMeter::LoudnessMeter(int fs) : subLen_(std::max(1, fs / 10)) {
    // K-weighting filters for any sample rate (BS.1770-4 / libebur128 form).
    {
        const double f0 = 1681.974450955533, G = 3.999843853973347, Q = 0.7071752369554196;
        const double K = std::tan(M_PI * f0 / fs);
        const double Vh = std::pow(10.0, G / 20.0), Vb = std::pow(Vh, 0.4996667741545416);
        const double a0 = 1.0 + K / Q + K * K;
        shelf_.b0 = (Vh + Vb * K / Q + K * K) / a0;
        shelf_.b1 = 2.0 * (K * K - Vh) / a0;
        shelf_.b2 = (Vh - Vb * K / Q + K * K) / a0;
        shelf_.a1 = 2.0 * (K * K - 1.0) / a0;
        shelf_.a2 = (1.0 - K / Q + K * K) / a0;
    }
    {
        const double f0 = 38.13547087602444, Q = 0.5003270373238773;
        const double K = std::tan(M_PI * f0 / fs);
        const double a0 = 1.0 + K / Q + K * K;
        highpass_.b0 = 1.0; highpass_.b1 = -2.0; highpass_.b2 = 1.0;
        highpass_.a1 = 2.0 * (K * K - 1.0) / a0;
        highpass_.a2 = (1.0 - K / Q + K * K) / a0;
    }
}

void LoudnessMeter::add(const float* in, int frames) {
    for (int i = 0; i < frames; ++i) {
        double e = 0;
        for (int c = 0; c < 2; ++c) {
            double y = highpass_.run(shelf_.run(in[i * 2 + c], c), c);
            e += y * y;  // L and R weight 1.0
        }
        subSum_ += e;
        if (++subFill_ == subLen_) {
            subs_.push_back(subSum_ / subLen_);
            subSum_ = 0;
            subFill_ = 0;
        }
    }
}

double LoudnessMeter::integrated() const {
    if (subs_.size() < 4) return -INFINITY;
    std::vector<double> blocks;  // 400 ms blocks, 75 % overlap
    blocks.reserve(subs_.size());
    for (size_t i = 3; i < subs_.size(); ++i) blocks.push_back((subs_[i - 3] + subs_[i - 2] + subs_[i - 1] + subs_[i]) / 4.0);
    auto lufs = [](double ms) { return -0.691 + 10.0 * std::log10(std::max(ms, 1e-20)); };
    double sum = 0;
    int n = 0;
    for (double b : blocks) if (lufs(b) > -70.0) { sum += b; ++n; }
    if (n == 0) return -INFINITY;
    const double relGate = lufs(sum / n) - 10.0;
    sum = 0;
    n = 0;
    for (double b : blocks) if (lufs(b) > -70.0 && lufs(b) > relGate) { sum += b; ++n; }
    return n ? lufs(sum / n) : -INFINITY;
}

// ------------------------------------------------------------- limiter ----

TruePeakLimiter::TruePeakLimiter(int fs, float ceilingDb, float releaseMs, float lookaheadMs)
    : ceiling_(std::pow(10.f, ceilingDb / 20.f)),
      window_(std::max(2, (int)(fs * lookaheadMs / 1000.f))),
      releaseCoef_(1.f - std::exp(-1.f / (fs * releaseMs / 1000.f))),
      histL_(kTaps, 0.f), histR_(kTaps, 0.f), hold_(window_, 1.f) {
    holdSum_ = window_;
    // Windowed-sinc interpolators for the 3 points between two samples (4x).
    for (int p = 0; p < 3; ++p) {
        const double frac = (p + 1) / 4.0;
        double norm = 0;
        for (int k = 0; k < kTaps; ++k) {
            const double t = (k - (kTaps / 2 - 1)) - frac;  // tap distance from the new point
            const double sinc = std::fabs(t) < 1e-9 ? 1.0 : std::sin(M_PI * t) / (M_PI * t);
            const double w = 0.5 + 0.5 * std::cos(M_PI * t / 7.0);  // Hann, wider than the taps
            phases_[p][k] = (float)(sinc * w);
            norm += sinc * w;
        }
        for (int k = 0; k < kTaps; ++k) phases_[p][k] = (float)(phases_[p][k] / norm);
    }
    delay_.assign((size_t)latency() * 2, 0.f);
}

float TruePeakLimiter::truePeak(const float* h) const {
    float pk = std::fabs(h[kTaps / 2 - 1]);
    for (int p = 0; p < 3; ++p) {
        float s = 0;
        for (int k = 0; k < kTaps; ++k) s += phases_[p][k] * h[k];
        pk = std::max(pk, std::fabs(s));
    }
    return pk;
}

void TruePeakLimiter::process(float* io, int frames) {
    const int lat = latency();
    for (int i = 0; i < frames; ++i) {
        const float l = io[i * 2], r = io[i * 2 + 1];
        // History for the true-peak estimate (sample n - kTaps/2 is the centre).
        std::rotate(histL_.begin(), histL_.begin() + 1, histL_.end());
        std::rotate(histR_.begin(), histR_.begin() + 1, histR_.end());
        histL_.back() = l;
        histR_.back() = r;
        const float pk = std::max(truePeak(histL_.data()), truePeak(histR_.data()));
        const float need = pk > ceiling_ ? ceiling_ / pk : 1.f;
        // Sliding minimum of the required gain over the look-ahead window.
        while (!minQ_.empty() && minQ_.back().second >= need) minQ_.pop_back();
        minQ_.emplace_back(n_, need);
        while (minQ_.front().first <= n_ - window_) minQ_.pop_front();
        float g = minQ_.front().second;
        // Smooth release, instant attack (the boxcar below handles the attack ramp).
        release_ = std::min(g, release_ + (1.f - release_) * releaseCoef_);
        holdSum_ += release_ - hold_[holdPos_];
        hold_[holdPos_] = release_;
        holdPos_ = (holdPos_ + 1) % window_;
        const float gain = (float)(holdSum_ / window_);
        // Delay audio so the gain arrives with (and before) its peak.
        const float dl = delay_[delayPos_ * 2], dr = delay_[delayPos_ * 2 + 1];
        delay_[delayPos_ * 2] = l;
        delay_[delayPos_ * 2 + 1] = r;
        delayPos_ = (delayPos_ + 1) % lat;
        io[i * 2] = std::clamp(dl * gain, -ceiling_, ceiling_);
        io[i * 2 + 1] = std::clamp(dr * gain, -ceiling_, ceiling_);
        ++n_;
    }
}

// ------------------------------------------------------------- master -----

bool masterFile(const std::string& inPath, const std::string& outPath, const std::string& format, int kbps,
                const MasterOptions& opt, std::atomic<float>& progress, const std::atomic<bool>& cancel,
                std::string* err, double* measuredLufs) {
    progress.store(0.f);
    WavReader in;
    if (!in.open(inPath, err)) return false;
    const int fs = in.sampleRate();
    const int64_t total = std::max<int64_t>(1, in.totalFrames());
    constexpr int kBlock = 8192;
    std::vector<float> buf(kBlock * 2);
    const bool normalize = !std::isnan(opt.targetLufs);
    const float passes = normalize ? 2.f : 1.f;

    float gain = 1.f;
    if (normalize || measuredLufs) {
        LoudnessMeter meter(fs);
        int64_t done = 0;
        for (int n; (n = in.read(buf.data(), kBlock)) > 0;) {
            if (cancel.load()) { if (err) *err = "cancelled"; return false; }
            meter.add(buf.data(), n);
            done += n;
            progress.store((float)done / total / passes);
        }
        const double lufs = meter.integrated();
        if (measuredLufs) *measuredLufs = lufs;
        if (normalize && std::isfinite(lufs)) gain = (float)std::pow(10.0, std::clamp(opt.targetLufs - lufs, -20.0, 18.0) / 20.0);
        in.rewind();
    }

    auto writer = makeWriter(format, kbps);
    writer->setTags(opt.title, opt.artist);
    if (!writer->open(outPath, fs, err)) return false;
    TruePeakLimiter lim(fs, opt.ceilingDb);
    const int lat = lim.latency();
    int skip = lat;  // drop the limiter's start-up delay
    int64_t done = 0;
    bool ok = true;
    auto emit = [&](float* p, int n) {
        lim.process(p, n);
        int off = std::min(skip, n);
        skip -= off;
        if (n - off > 0 && !writer->write(p + off * 2, n - off)) {
            if (err) *err = "write failed (disk full?)";
            ok = false;
        }
    };
    for (int n; ok && (n = in.read(buf.data(), kBlock)) > 0;) {
        if (cancel.load()) { if (err) *err = "cancelled"; ok = false; break; }
        if (gain != 1.f) for (int i = 0; i < n * 2; ++i) buf[i] *= gain;
        emit(buf.data(), n);
        done += n;
        progress.store(((passes - 1.f) + (float)done / total) / passes);
    }
    if (ok) {  // flush the look-ahead
        std::fill(buf.begin(), buf.end(), 0.f);
        emit(buf.data(), lat);
    }
    ok = writer->close() && ok;
    if (!ok) std::remove(outPath.c_str());
    progress.store(1.f);
    return ok;
}

}  // namespace phase
