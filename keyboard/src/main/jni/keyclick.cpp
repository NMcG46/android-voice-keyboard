/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Plays the key sounds on Android's fastest audio path. The stream runs while someone types, so a key only has to leave
 * a note for the next few milliseconds of sound: no loading, no waking up, no going through another app.
 */
#include <aaudio/AAudio.h>
#include <jni.h>

#include <algorithm>
#include <atomic>

#include "keyclick_sounds.h"

namespace {

using namespace keyclick;

constexpr int VOICES = 12; // more than anyone's fingers, so no sound cuts off another
constexpr uint32_t QUEUE = 32;

struct Press {
    int kind;
    int variant;
    float left, right;
};

struct Voice {
    const std::vector<float> *sound = nullptr;
    size_t at = 0;
    float left = 0, right = 0;
};

std::vector<float> sounds[KINDS][VARIANTS];
Voice voices[VOICES];
Press queue[QUEUE];
std::atomic<uint32_t> written{0}, taken{0}; // one thread writes presses, the audio thread takes them
std::atomic<bool> lost{false};
AAudioStream *stream = nullptr; // only touched by the thread that opens, pauses and closes

aaudio_data_callback_result_t fill(AAudioStream *, void *, void *data, int32_t frames) {
    auto *out = static_cast<float *>(data);
    std::fill(out, out + frames * 2, 0.0f);
    const uint32_t end = written.load(std::memory_order_acquire);
    uint32_t next = taken.load(std::memory_order_relaxed);
    for (; next != end; next++) {
        const Press &press = queue[next % QUEUE];
        Voice *voice = voices; // a free one, or else the one closest to its end
        for (Voice &v : voices) {
            if (!v.sound) { voice = &v; break; }
            if (v.at > voice->at) voice = &v;
        }
        *voice = {&sounds[press.kind][press.variant], 0, press.left, press.right};
    }
    taken.store(next, std::memory_order_release);
    for (Voice &voice : voices) {
        if (!voice.sound) continue;
        const size_t count = std::min(static_cast<size_t>(frames), voice.sound->size() - voice.at);
        const float *in = voice.sound->data() + voice.at;
        for (size_t i = 0; i < count; i++) {
            out[i * 2] += in[i] * voice.left;
            out[i * 2 + 1] += in[i] * voice.right;
        }
        voice.at += count;
        if (voice.at >= voice.sound->size()) voice.sound = nullptr;
    }
    for (int32_t i = 0; i < frames * 2; i++) out[i] = std::max(-1.0f, std::min(1.0f, out[i]));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

/** Headphones came or went, or the phone took the sound away: it is opened again with the next key. */
void onError(AAudioStream *, void *, aaudio_result_t) { lost.store(true); }

void close() {
    if (!stream) return;
    AAudioStream_requestStop(stream);
    AAudioStream_close(stream);
    stream = nullptr;
    for (Voice &voice : voices) voice = {};
}

bool open(int style) {
    close();
    lost.store(false);
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_ASSISTANCE_SONIFICATION); // follows the System volume
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_SONIFICATION);
    AAudioStreamBuilder_setDataCallback(builder, fill, nullptr);
    AAudioStreamBuilder_setErrorCallback(builder, onError, nullptr);
    const aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) {
        stream = nullptr;
        return false;
    }
    AAudioStream_setBufferSizeInFrames(stream, AAudioStream_getFramesPerBurst(stream) * 2);
    const int rate = AAudioStream_getSampleRate(stream);
    for (int kind = 0; kind < KINDS; kind++)
        for (int variant = 0; variant < VARIANTS; variant++) sounds[kind][variant] = render(style, kind, variant, rate);
    return true;
}

} // namespace

#define JNI(result, name) extern "C" JNIEXPORT result JNICALL Java_helium314_keyboard_latin_sound_KeyClick_##name

JNI(jboolean, open)(JNIEnv *, jobject, jint style) { return open(style); }

JNI(jboolean, start)(JNIEnv *, jobject) {
    return stream && !lost.load() && AAudioStream_requestStart(stream) == AAUDIO_OK;
}

JNI(void, pause)(JNIEnv *, jobject) {
    if (stream) AAudioStream_requestPause(stream);
}

JNI(void, nativeClose)(JNIEnv *, jobject) { close(); }

/** False when the sound has to be opened again. */
JNI(jboolean, press)(JNIEnv *, jobject, jint kind, jint variant, jfloat left, jfloat right) {
    if (lost.load()) return false;
    const uint32_t at = written.load(std::memory_order_relaxed);
    if (at - taken.load(std::memory_order_acquire) >= QUEUE) return true;
    queue[at % QUEUE] = {kind % KINDS, variant % VARIANTS, left, right};
    written.store(at + 1, std::memory_order_release);
    return true;
}
