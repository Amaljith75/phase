// MP3 output through LAME (libmp3lame.so, LGPL, linked dynamically).
#ifdef PHASE_WITH_LAME
#include <lame.h>

#include <cstdio>
#include <vector>

#include "AudioWriters.h"

namespace phase {
namespace {

class Mp3Writer : public AudioFileWriter {
public:
    explicit Mp3Writer(int kbps) : kbps_(kbps) {}
    ~Mp3Writer() override { close(); }

    void setTags(const std::string& title, const std::string& artist) override {
        title_ = title;
        artist_ = artist;
    }

    bool open(const std::string& path, int sampleRate, std::string* err) override {
        close();
        f_ = fopen(path.c_str(), "wb+");
        if (!f_) {
            if (err) *err = "cannot create " + path;
            return false;
        }
        gf_ = lame_init();
        lame_set_in_samplerate(gf_, sampleRate);
        lame_set_out_samplerate(gf_, sampleRate == 44100 || sampleRate == 48000 ? sampleRate : 44100);
        lame_set_num_channels(gf_, 2);
        lame_set_mode(gf_, JOINT_STEREO);
        lame_set_quality(gf_, 2);  // high-quality noise shaping and psychoacoustics ("-h")
        if (kbps_ <= 0) {
            lame_set_VBR(gf_, vbr_default);
            lame_set_VBR_quality(gf_, 0.f);  // V0: transparent, ~245 kbps
            lame_set_bWriteVbrTag(gf_, 1);
        } else {
            lame_set_VBR(gf_, vbr_off);
            lame_set_brate(gf_, kbps_);
            lame_set_bWriteVbrTag(gf_, 0);
        }
        if (!title_.empty() || !artist_.empty()) {
            id3tag_init(gf_);
            id3tag_add_v2(gf_);
            if (!title_.empty()) id3tag_set_title(gf_, title_.c_str());
            if (!artist_.empty()) id3tag_set_artist(gf_, artist_.c_str());
        }
        if (lame_init_params(gf_) < 0) {
            if (err) *err = "MP3 encoder setup failed";
            close();
            return false;
        }
        frames_ = 0;
        return true;
    }

    bool write(const float* in, int frames) override {
        if (!gf_) return false;
        out_.resize((size_t)(1.25 * frames) + 7200);
        int n = lame_encode_buffer_interleaved_ieee_float(gf_, in, frames, out_.data(), (int)out_.size());
        if (n < 0) return false;
        frames_ += frames;
        return fwrite(out_.data(), 1, (size_t)n, f_) == (size_t)n;
    }

    bool close() override {
        if (!f_) return true;
        bool ok = true;
        if (gf_) {
            out_.resize(7200);
            int n = lame_encode_flush(gf_, out_.data(), (int)out_.size());
            if (n > 0) ok = fwrite(out_.data(), 1, (size_t)n, f_) == (size_t)n;
            if (kbps_ <= 0) lame_mp3_tags_fid(gf_, f_);  // VBR seek table / exact length
            lame_close(gf_);
            gf_ = nullptr;
        }
        ok = fclose(f_) == 0 && ok;
        f_ = nullptr;
        return ok;
    }

private:
    int kbps_;
    FILE* f_ = nullptr;
    lame_global_flags* gf_ = nullptr;
    std::string title_, artist_;
    std::vector<unsigned char> out_;
};

}  // namespace

std::unique_ptr<AudioFileWriter> makeMp3Writer(int bitrateKbps) { return std::make_unique<Mp3Writer>(bitrateKbps); }

}  // namespace phase
#endif
