/*
 * SPDX-License-Identifier: GPL-3.0-only
 * The sounds of the keys: recordings of real things, and a few made here. All of them start with their very first
 * sample, so nothing of the clip itself can make a key sound late.
 */
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

#include "keyclick_recordings.h"

namespace keyclick {

enum Kind { LETTER, SPACE, DELETE, ENTER, KINDS };
constexpr int RATE = 48000; // of all sounds, see fit() for a phone that wants another one
constexpr int MAX_LENGTH = RATE / 4;

struct Sound {
    int16_t samples[MAX_LENGTH];
    int length = 0;
};

struct Recording {
    const int16_t *samples;
    int length;
};

#define RECORDING(name) {name, static_cast<int>(sizeof(name) / sizeof(name[0]))}
constexpr Recording RECORDINGS[] = {RECORDING(WOOD), RECORDING(BLOCK), RECORDING(KEY), RECORDING(MARIMBA), RECORDING(DROP)};
#undef RECORDING
constexpr int RECORDING_COUNT = sizeof(RECORDINGS) / sizeof(RECORDINGS[0]);

struct Style {
    float popHigh, popLow; // the pop slides from the first pitch to the second, in Hz
    float popMs;           // how fast it fades
    float click;           // how much of the short, bright click at the start
    float clickMs;
    float body, bodyHz, bodyMs; // the low thump underneath
};

// the styles after the recordings
constexpr Style STYLES[] = {
    {1900, 620, 13, 0.55f, 1.6f, 0.45f, 210, 20}, // click and pop
    {1100, 420, 11, 0.12f, 1.2f, 0.40f, 170, 16}, // soft
    {900, 260, 20, 0.35f, 2.2f, 0.80f, 120, 30},  // deep
};
constexpr int STYLE_COUNT = sizeof(STYLES) / sizeof(STYLES[0]);

/** Bigger keys sound lower: space and enter. Delete is a little lighter. */
inline float pitchOf(int kind) {
    constexpr float SIZE[KINDS] = {1.0f, 0.8f, 1.13f, 0.87f};
    return SIZE[kind];
}

inline void play(const Recording &recording, float pitch, Sound &out) {
    out.length = std::min(MAX_LENGTH, static_cast<int>((recording.length - 1) / pitch));
    for (int i = 0; i < out.length; i++) {
        const float at = i * pitch;
        const int before = static_cast<int>(at);
        const float part = at - before;
        const float sample = recording.samples[before] * (1 - part) + recording.samples[before + 1] * part;
        out.samples[i] = static_cast<int16_t>(sample * 0.8f);
    }
}

inline float madeSample(const Style &s, float pitch, float stretch, float t, float &popPhase, float &bodyPhase, float bright) {
    constexpr float TWO_PI = 6.2831853f;
    popPhase += TWO_PI * (s.popLow + (s.popHigh - s.popLow) * std::exp(-t / 4.0f)) * pitch / RATE;
    bodyPhase += TWO_PI * s.bodyHz * pitch / RATE;
    return std::sin(popPhase) * std::exp(-t / (s.popMs * stretch * 0.5f))
        + s.click * bright * std::exp(-t / s.clickMs)
        + s.body * std::sin(bodyPhase) * std::exp(-t / (s.bodyMs * stretch * 0.5f));
}

inline void make(const Style &style, int kind, Sound &out) {
    constexpr float LENGTH[KINDS] = {1.0f, 1.35f, 0.85f, 1.25f};
    constexpr float MS = RATE / 1000.0f;
    out.length = static_cast<int>(90 * MS);
    float peak = 1;
    for (int pass = 0; pass < 2; pass++) { // the first only finds how loud it gets
        uint32_t noise = 0x9E3779B9u + kind;
        float popPhase = 0, bodyPhase = 0, lastNoise = 0, highest = 0;
        for (int i = 0; i < out.length; i++) {
            noise ^= noise << 13; noise ^= noise >> 17; noise ^= noise << 5;
            const float white = static_cast<float>(noise) / 2147483648.0f - 1.0f;
            const float sample = madeSample(style, pitchOf(kind), LENGTH[kind], i / MS, popPhase, bodyPhase, white - lastNoise)
                * std::min(1.0f, (out.length - i) / (10 * MS));
            lastNoise = white;
            highest = std::max(highest, std::fabs(sample));
            if (pass == 1) out.samples[i] = static_cast<int16_t>(sample * 0.8f / peak * 32000);
        }
        peak = highest;
    }
}

/**
 * A tap that phone speakers can really play: they hardly give anything below 1000 Hz, which is where wood alone has most of
 * its sound. The start is the real keyboard key, with a short bit of the wood block and of the warm wood in it.
 */
inline void crisp(float pitch, Sound &out) {
    struct Part { const Recording &recording; float loud, fadeMs; };
    const Part parts[] = {{RECORDINGS[2], 0.9f, 8}, {RECORDINGS[1], 0.35f, 4}, {RECORDINGS[0], 0.35f, 5}};
    out.length = static_cast<int>(RATE * 0.04f);
    float peak = 1;
    for (int pass = 0; pass < 2; pass++) { // the first only finds how loud it gets
        float highest = 0;
        for (int i = 0; i < out.length; i++) {
            float sample = 0;
            const int at = static_cast<int>(i * pitch);
            for (const Part &part : parts)
                if (at < part.recording.length)
                    sample += part.recording.samples[at] * part.loud * std::exp(-i * 1000.0f / RATE / part.fadeMs);
            highest = std::max(highest, std::fabs(sample));
            if (pass == 1) out.samples[i] = static_cast<int16_t>(sample * 0.9f * 32000 / peak);
        }
        peak = std::max(1.0f, highest);
    }
}

constexpr int CRISP = RECORDING_COUNT + STYLE_COUNT;

inline void render(int style, int kind, Sound &out) {
    if (style == CRISP) crisp(pitchOf(kind), out);
    else if (style < RECORDING_COUNT) play(RECORDINGS[std::max(style, 0)], pitchOf(kind), out);
    else make(STYLES[std::min(style - RECORDING_COUNT, STYLE_COUNT - 1)], kind, out);
}

/** For a phone that plays at another rate than ours. Letting Android convert it would take the slow way to the speaker. */
inline void fit(Sound &sound, int rate) {
    if (rate == RATE || rate < 8000) return;
    static Sound from; // too big for the stack, and only one thread opens the sound
    from = sound;
    const float step = static_cast<float>(RATE) / rate;
    sound.length = std::min(MAX_LENGTH, static_cast<int>((from.length - 1) / step));
    for (int i = 0; i < sound.length; i++) {
        const float at = i * step;
        const int before = std::min(static_cast<int>(at), from.length - 2);
        const float part = at - before;
        sound.samples[i] = static_cast<int16_t>(from.samples[before] * (1 - part) + from.samples[before + 1] * part);
    }
}

} // namespace keyclick
