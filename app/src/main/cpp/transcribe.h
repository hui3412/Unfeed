// The part of the transcription that doesn't need Java, so it can be tested on a computer.
#pragma once
#include <atomic>
#include <sstream>
#include <string>
#include <vector>
#include "whisper.h"

struct ChunkResult { bool ok = false; std::string language, text; };

// Picks the most likely language, but only among `allowed` (comma separated codes, empty = all).
inline std::string pick_language(whisper_context *ctx, const float *pcm, int n, int threads, const std::string &allowed) {
    if (whisper_pcm_to_mel(ctx, pcm, n, threads) != 0) return "en";
    std::vector<float> p(whisper_lang_max_id() + 1, 0.0f);
    const int best = whisper_lang_auto_detect(ctx, 0, threads, p.data());
    if (best < 0) return "en";
    if (allowed.empty()) return whisper_lang_str(best);
    std::string item, choice; float top = -1;
    std::stringstream ss(allowed);
    while (std::getline(ss, item, ',')) {
        const int i = whisper_lang_id(item.c_str());
        if (i >= 0 && p[i] > top) { top = p[i]; choice = item; }
    }
    return choice.empty() ? whisper_lang_str(best) : choice;
}

inline ChunkResult transcribe_chunk(whisper_context *ctx, const float *pcm, int n, int threads,
                                    const std::string &allowed, bool translate, std::atomic<bool> *cancel) {
    ChunkResult r;
    r.language = !whisper_is_multilingual(ctx) ? "en"
        : (allowed.size() == 2 ? allowed : pick_language(ctx, pcm, n, threads, allowed));
    whisper_full_params w = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    w.n_threads = threads;
    w.language = r.language.c_str();
    w.translate = translate;
    w.no_context = true;
    w.no_timestamps = true;
    w.suppress_nst = true;
    w.print_progress = w.print_realtime = w.print_timestamps = w.print_special = false;
    w.abort_callback = [](void *d) { return static_cast<std::atomic<bool> *>(d)->load(); };
    w.abort_callback_user_data = cancel;
    if (whisper_full(ctx, w, pcm, n) != 0) return r;
    for (int i = 0; i < whisper_full_n_segments(ctx); i++) r.text += whisper_full_get_segment_text(ctx, i);
    r.ok = true;
    return r;
}
