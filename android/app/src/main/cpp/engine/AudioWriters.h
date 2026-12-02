// File writers for recorded/exported audio: WAV (16-bit dithered, 24-bit,
// 32-bit float) and MP3 (LAME, when built with PHASE_WITH_LAME). M4A/AAC is
// encoded from 16-bit WAV by the platform codec. Not real-time safe — used
// from worker threads.
#pragma once

#include <cstdint>
#include <cstdio>
#include <memory>
#include <string>
#include <vector>

namespace phase {

class AudioFileWriter {
public:
    virtual ~AudioFileWriter() = default;
    virtual bool open(const std::string& path, int sampleRate, std::string* err) = 0;
    // Interleaved stereo float frames.
    virtual bool write(const float* interleaved, int frames) = 0;
    virtual bool close() = 0;
    // Title/artist tags where the format supports them (MP3). Call before open().
    virtual void setTags(const std::string& /*title*/, const std::string& /*artist*/) {}
    int64_t framesWritten() const { return frames_; }

protected:
    int64_t frames_ = 0;
    uint32_t dither_ = 22222;
    inline float tpdf() {
        dither_ = dither_ * 1664525u + 1013904223u;
        float r1 = (float)(dither_ >> 8) / 16777216.f;
        dither_ = dither_ * 1664525u + 1013904223u;
        float r2 = (float)(dither_ >> 8) / 16777216.f;
        return r1 - r2;
    }
    // TPDF dither to 16 bit.
    inline int16_t toInt16(float x) {
        float v = x * 32767.f + tpdf();
        if (v > 32767.f) v = 32767.f;
        if (v < -32768.f) v = -32768.f;
        return (int16_t)(v < 0 ? v - 0.5f : v + 0.5f);
    }
    inline int32_t toInt24(float x) {
        float v = x * 8388607.f + tpdf();
        if (v > 8388607.f) v = 8388607.f;
        if (v < -8388608.f) v = -8388608.f;
        return (int32_t)(v < 0 ? v - 0.5f : v + 0.5f);
    }
};

class WavWriter : public AudioFileWriter {
public:
    /** bits: 16 (dithered), 24 (dithered) or 32 (IEEE float, keeps overs > 0 dBFS). */
    explicit WavWriter(int bits = 16) : bits_(bits) {}
    ~WavWriter() override { close(); }
    bool open(const std::string& path, int sampleRate, std::string* err) override;
    bool write(const float* interleaved, int frames) override;
    bool close() override;

private:
    int bits_;
    FILE* f_ = nullptr;
    int sampleRate_ = 44100;
    std::vector<uint8_t> tmp_;
};

/**
 * Formats: "wav" (16-bit), "wav24", "wavf" (32-bit float), "mp3".
 * kbps for MP3: 0 = VBR V0 (best), otherwise constant bitrate.
 */
std::unique_ptr<AudioFileWriter> makeWriter(const std::string& format, int bitrateKbps);

#ifdef PHASE_WITH_LAME
std::unique_ptr<AudioFileWriter> makeMp3Writer(int bitrateKbps);
#endif

/** Reads 16/24-bit PCM or 32-bit float WAV as interleaved stereo float. */
class WavReader {
public:
    ~WavReader() { close(); }
    bool open(const std::string& path, std::string* err);
    /** Returns frames read (0 at end). */
    int read(float* interleaved, int maxFrames);
    bool rewind();
    void close();
    int sampleRate() const { return rate_; }
    int64_t totalFrames() const { return total_; }

private:
    FILE* f_ = nullptr;
    int rate_ = 0, channels_ = 0, bits_ = 0;
    bool float_ = false;
    long dataPos_ = 0;
    int64_t total_ = 0, pos_ = 0;
    std::vector<uint8_t> raw_;
};

}  // namespace phase
