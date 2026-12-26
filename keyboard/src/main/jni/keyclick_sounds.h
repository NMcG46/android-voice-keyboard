/*
 * SPDX-License-Identifier: GPL-3.0-only
 * The sounds of the keys, made here instead of played from files: they start with their very first sample, so nothing
 * of the clip itself can make a key sound late.
 */
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace keyclick {

enum Kind { LETTER, SPACE, DELETE, ENTER, KINDS };
constexpr int VARIANTS = 4; // the same sound over and over gets tiring

struct Style {
    float popHigh, popLow; // the pop slides from the first pitch to the second, in Hz
    float popMs;           // how fast it fades
    float click;           // how much of the short, bright click at the start
    float clickMs;
    float body, bodyHz, bodyMs; // the low thump underneath
};

constexpr Style STYLES[] = {
    {1900, 620, 13, 0.55f, 1.6f, 0.45f, 210, 20}, // click and pop
    {1100, 420, 11, 0.12f, 1.2f, 0.40f, 170, 16}, // soft
    {900, 260, 20, 0.35f, 2.2f, 0.80f, 120, 30},  // deep
};
constexpr int STYLE_COUNT = sizeof(STYLES) / sizeof(STYLES[0]);

inline std::vector<float> render(int style, int kind, int variant, int rate) {
    const Style &s = STYLES[style < 0 || style >= STYLE_COUNT ? 0 : style];
    // Space and enter are bigger keys and sound like it, delete is a little lighter.
    const float size[KINDS] = {1.0f, 0.74f, 1.16f, 0.82f};
    const float length[KINDS] = {1.0f, 1.35f, 0.85f, 1.25f};
    const float pitch = size[kind] * (1.0f + (variant - (VARIANTS - 1) / 2.0f) * 0.035f);
    const float stretch = length[kind];
    const float twoPi = 6.2831853f;
    const float ms = rate / 1000.0f;

    std::vector<float> out(static_cast<size_t>(90 * ms));
    uint32_t noise = 0x9E3779B9u * (variant + 1) + kind;
    float popPhase = 0, bodyPhase = 0, lastNoise = 0, peak = 0;
    for (size_t i = 0; i < out.size(); i++) {
        const float t = i / ms; // in milliseconds
        const float hz = (s.popLow + (s.popHigh - s.popLow) * std::exp(-t / 4.0f)) * pitch;
        popPhase += twoPi * hz / rate;
        bodyPhase += twoPi * s.bodyHz * pitch / rate;
        noise ^= noise << 13; noise ^= noise >> 17; noise ^= noise << 5;
        const float white = static_cast<float>(noise) / 2147483648.0f - 1.0f;
        const float bright = white - lastNoise;
        lastNoise = white;
        const float sample = std::sin(popPhase) * std::exp(-t / (s.popMs * stretch * 0.5f))
            + s.click * bright * std::exp(-t / s.clickMs)
            + s.body * std::sin(bodyPhase) * std::exp(-t / (s.bodyMs * stretch * 0.5f));
        const float fadeOut = std::min(1.0f, (out.size() - i) / (10 * ms));
        out[i] = sample * fadeOut;
        peak = std::max(peak, std::fabs(out[i]));
    }
    for (float &sample : out) sample *= 0.8f / peak;
    return out;
}

} // namespace keyclick
