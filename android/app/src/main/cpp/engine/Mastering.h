// Final mastering for saved songs: loudness measurement (ITU-R BS.1770-4,
// EBU R128 gating), gain to a target loudness, and a look-ahead true-peak
// limiter so nothing clips — in the file or after MP3/AAC encoding.
#pragma once

#include <atomic>
#include <cmath>
#include <deque>
#include <string>
#include <vector>

namespace phase {

/** Integrated loudness (LUFS) of a stereo signal, fed in blocks. */
class LoudnessMeter {
public:
    explicit LoudnessMeter(int sampleRate);
    void add(const float* interleaved, int frames);
    /** Integrated loudness in LUFS; -INFINITY for silence. */
    double integrated() const;

private:
    struct Biquad {
        double b0, b1, b2, a1, a2;
        double z1[2] = {0, 0}, z2[2] = {0, 0};
        inline double run(double x, int c) {
            double y = b0 * x + z1[c];
            z1[c] = b1 * x - a1 * y + z2[c];
            z2[c] = b2 * x - a2 * y;
            return y;
        }
    };
    Biquad shelf_{}, highpass_{};
    int subLen_;          // 100 ms
    int subFill_ = 0;
    double subSum_ = 0;
    std::vector<double> subs_;  // mean square per 100 ms
};

/** Look-ahead limiter on estimated true peaks (4x oversampled), linked stereo. */
class TruePeakLimiter {
public:
    TruePeakLimiter(int sampleRate, float ceilingDb, float releaseMs = 120.f, float lookaheadMs = 5.f);
    /** Processes in place; output is delayed by latency() frames. */
    void process(float* interleaved, int frames);
    int latency() const { return kTaps / 2 + window_ - 1; }

private:
    static constexpr int kTaps = 12;
    float truePeak(const float* hist) const;  // around hist[kTaps/2 - 1 .. kTaps/2]
    float ceiling_;
    int window_;
    float releaseCoef_;
    float phases_[3][kTaps];
    std::vector<float> histL_, histR_;           // last kTaps input samples
    std::deque<std::pair<long, float>> minQ_;    // sliding minimum of required gain
    std::vector<float> hold_;                    // ring of smoothed gains (boxcar)
    double holdSum_ = 0;
    int holdPos_ = 0;
    float release_ = 1.f;
    std::vector<float> delay_;                   // audio delay line (interleaved)
    int delayPos_ = 0;
    long n_ = 0;
};

struct MasterOptions {
    double targetLufs = NAN;   // NaN: keep the mix level
    float ceilingDb = -1.f;    // true-peak ceiling
    std::string title, artist; // tags (MP3)
};

/**
 * Reads [inPath] (WAV), masters it and writes [outPath] in [format]
 * ("wav", "wav24", "wavf", "mp3"). Progress 0..1.
 */
bool masterFile(const std::string& inPath, const std::string& outPath, const std::string& format, int kbps,
                const MasterOptions& opt, std::atomic<float>& progress, const std::atomic<bool>& cancel,
                std::string* err, double* measuredLufs = nullptr);

}  // namespace phase
