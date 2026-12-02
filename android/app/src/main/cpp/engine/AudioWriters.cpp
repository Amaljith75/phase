#include "AudioWriters.h"

#include <algorithm>
#include <cstring>

namespace phase {

namespace {
void put32(uint8_t* p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
void put16(uint8_t* p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
uint32_t get32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }
uint16_t get16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }

void writeWavHeader(FILE* f, int sampleRate, int bits, uint32_t dataBytes) {
    const bool isFloat = bits == 32;
    const int bytesPerFrame = 2 * bits / 8;
    uint8_t h[44];
    std::memcpy(h, "RIFF", 4);
    put32(h + 4, 36 + dataBytes);
    std::memcpy(h + 8, "WAVEfmt ", 8);
    put32(h + 16, 16);
    put16(h + 20, isFloat ? 3 : 1);  // IEEE float : PCM
    put16(h + 22, 2);                // stereo
    put32(h + 24, sampleRate);
    put32(h + 28, sampleRate * bytesPerFrame);
    put16(h + 32, bytesPerFrame);
    put16(h + 34, bits);
    std::memcpy(h + 36, "data", 4);
    put32(h + 40, dataBytes);
    fwrite(h, 1, 44, f);
}
}  // namespace

bool WavWriter::open(const std::string& path, int sampleRate, std::string* err) {
    close();
    f_ = fopen(path.c_str(), "wb");
    if (!f_) {
        if (err) *err = "cannot create " + path;
        return false;
    }
    sampleRate_ = sampleRate;
    frames_ = 0;
    writeWavHeader(f_, sampleRate_, bits_, 0);
    return true;
}

bool WavWriter::write(const float* in, int frames) {
    if (!f_) return false;
    const int n = frames * 2;
    const int bps = bits_ / 8;
    tmp_.resize((size_t)n * bps);
    uint8_t* o = tmp_.data();
    for (int i = 0; i < n; ++i) {
        if (bits_ == 16) {
            int16_t v = toInt16(in[i]);
            put16(o, (uint16_t)v);
            o += 2;
        } else if (bits_ == 24) {
            int32_t v = toInt24(in[i]);
            o[0] = v & 0xFF; o[1] = (v >> 8) & 0xFF; o[2] = (v >> 16) & 0xFF;
            o += 3;
        } else {
            std::memcpy(o, &in[i], 4);
            o += 4;
        }
    }
    size_t w = fwrite(tmp_.data(), 1, tmp_.size(), f_);
    frames_ += frames;
    return w == tmp_.size();
}

bool WavWriter::close() {
    if (!f_) return true;
    uint64_t bytes = (uint64_t)frames_ * 2 * (bits_ / 8);
    if (bytes > 0xFFFFFFF0ull) bytes = 0xFFFFFFF0ull;  // RIFF 4 GB limit
    fseek(f_, 0, SEEK_SET);
    writeWavHeader(f_, sampleRate_, bits_, (uint32_t)bytes);
    bool ok = fclose(f_) == 0;
    f_ = nullptr;
    return ok;
}

std::unique_ptr<AudioFileWriter> makeWriter(const std::string& format, int bitrateKbps) {
#ifdef PHASE_WITH_LAME
    if (format == "mp3") return makeMp3Writer(bitrateKbps);
#endif
    (void)bitrateKbps;
    if (format == "wav24") return std::make_unique<WavWriter>(24);
    if (format == "wavf") return std::make_unique<WavWriter>(32);
    return std::make_unique<WavWriter>(16);
}

// ---------------------------------------------------------------- reader --

bool WavReader::open(const std::string& path, std::string* err) {
    close();
    f_ = fopen(path.c_str(), "rb");
    auto fail = [&](const char* m) { if (err) *err = m; close(); return false; };
    if (!f_) return fail("cannot open WAV");
    uint8_t h[12];
    if (fread(h, 1, 12, f_) != 12 || std::memcmp(h, "RIFF", 4) || std::memcmp(h + 8, "WAVE", 4)) return fail("not a WAV file");
    bool haveFmt = false;
    for (;;) {
        uint8_t c[8];
        if (fread(c, 1, 8, f_) != 8) return fail("WAV has no data");
        uint32_t size = get32(c + 4);
        if (!std::memcmp(c, "fmt ", 4)) {
            std::vector<uint8_t> fmt(size);
            if (size < 16 || fread(fmt.data(), 1, size, f_) != size) return fail("bad WAV header");
            uint16_t tag = get16(&fmt[0]);
            channels_ = get16(&fmt[2]);
            rate_ = (int)get32(&fmt[4]);
            bits_ = get16(&fmt[14]);
            if (tag == 0xFFFE && size >= 26) tag = get16(&fmt[24]);  // WAVE_FORMAT_EXTENSIBLE
            float_ = tag == 3;
            if (!((tag == 1 && (bits_ == 16 || bits_ == 24)) || (tag == 3 && bits_ == 32)) || channels_ < 1 || channels_ > 2)
                return fail("unsupported WAV format");
            if (size & 1) fseek(f_, 1, SEEK_CUR);
            haveFmt = true;
        } else if (!std::memcmp(c, "data", 4)) {
            if (!haveFmt) return fail("bad WAV header");
            dataPos_ = ftell(f_);
            total_ = size / (channels_ * (bits_ / 8));
            // Header may hold 0 if the writer was killed; derive from file size.
            if (size == 0 || size >= 0xFFFFFFF0u) {
                fseek(f_, 0, SEEK_END);
                total_ = (ftell(f_) - dataPos_) / (channels_ * (bits_ / 8));
                fseek(f_, dataPos_, SEEK_SET);
            }
            pos_ = 0;
            return true;
        } else {
            fseek(f_, (long)(size + (size & 1)), SEEK_CUR);
        }
    }
}

int WavReader::read(float* out, int maxFrames) {
    if (!f_) return 0;
    const int64_t left = total_ - pos_;
    const int n = (int)std::min<int64_t>(maxFrames, left);
    if (n <= 0) return 0;
    const int bps = bits_ / 8;
    raw_.resize((size_t)n * channels_ * bps);
    const size_t got = fread(raw_.data(), (size_t)channels_ * bps, n, f_);
    const uint8_t* p = raw_.data();
    for (size_t i = 0; i < got; ++i) {
        float s[2];
        for (int c = 0; c < channels_; ++c) {
            if (float_) std::memcpy(&s[c], p, 4);
            else if (bps == 2) s[c] = (int16_t)get16(p) / 32768.f;
            else s[c] = (float)((int32_t)((uint32_t)p[0] << 8 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 24) >> 8) / 8388608.f;
            p += bps;
        }
        out[i * 2] = s[0];
        out[i * 2 + 1] = channels_ == 2 ? s[1] : s[0];
    }
    pos_ += (int64_t)got;
    return (int)got;
}

bool WavReader::rewind() {
    if (!f_) return false;
    pos_ = 0;
    return fseek(f_, dataPos_, SEEK_SET) == 0;
}

void WavReader::close() {
    if (f_) fclose(f_);
    f_ = nullptr;
}

}  // namespace phase
