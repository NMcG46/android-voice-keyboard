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
/** Nobody presses this many keys in the few milliseconds between two takes, so the sound has stopped without a word. */
constexpr uint32_t STALLED = 8;
constexpr int MOST_BURSTS = 6;

struct Press {
    int kind;
    float left, right;
};

struct Voice {
    const Sound *sound = nullptr;
    int at = 0;
    float left = 0, right = 0;
};

Sound sounds[KINDS];
int rendered = -1; // the style that is in sounds
Voice voices[VOICES];
Press queue[QUEUE];
std::atomic<uint32_t> written{0}, taken{0}; // one thread writes presses, the audio thread takes them
std::atomic<bool> lost{false};
int32_t late = 0; // only touched by the audio thread, and while there is none
AAudioStream *stream = nullptr; // only touched by the thread that opens, pauses and closes

aaudio_data_callback_result_t fill(AAudioStream *playing, void *, void *data, int32_t frames) {
    // the phone was too busy to ask in time, which swallows clicks: keep a little more ready
    const int32_t missed = AAudioStream_getXRunCount(playing);
    if (missed > late) {
        late = missed;
        const int32_t burst = AAudioStream_getFramesPerBurst(playing);
        const int32_t size = AAudioStream_getBufferSizeInFrames(playing);
        if (size < burst * MOST_BURSTS) AAudioStream_setBufferSizeInFrames(playing, size + burst);
    }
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
        *voice = {&sounds[press.kind], 0, press.left, press.right};
    }
    taken.store(next, std::memory_order_release);
    for (Voice &voice : voices) {
        if (!voice.sound) continue;
        const int count = std::min(static_cast<int>(frames), voice.sound->length - voice.at);
        const int16_t *in = voice.sound->samples + voice.at;
        for (int i = 0; i < count; i++) {
            const float sample = in[i] / 32768.0f;
            out[i * 2] += sample * voice.left;
            out[i * 2 + 1] += sample * voice.right;
        }
        voice.at += count;
        if (voice.at >= voice.sound->length) voice.sound = nullptr;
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

bool open(int style, bool fast) {
    close();
    lost.store(false);
    late = 0;
    taken.store(written.load()); // whatever is left over is long past
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSampleRate(builder, RATE);
    AAudioStreamBuilder_setPerformanceMode(builder, fast ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY : AAUDIO_PERFORMANCE_MODE_NONE);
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
    if (rendered != style)
        for (int kind = 0; kind < KINDS; kind++) render(style, kind, sounds[kind]);
    rendered = style;
    return true;
}

} // namespace

#define JNI(result, name) extern "C" JNIEXPORT result JNICALL Java_helium314_keyboard_latin_sound_KeyClick_##name

JNI(jboolean, open)(JNIEnv *, jobject, jint style, jboolean fast) { return open(style, fast); }

/** Whether what is open can go on. Starting a running stream again is an error for Android, so ask this first. */
JNI(jboolean, isAlive)(JNIEnv *, jobject) { return stream && !lost.load(); }

JNI(jboolean, start)(JNIEnv *, jobject) {
    return stream && !lost.load() && AAudioStream_requestStart(stream) == AAUDIO_OK;
}

JNI(void, pause)(JNIEnv *, jobject) {
    if (stream) AAudioStream_requestPause(stream);
}

JNI(void, nativeClose)(JNIEnv *, jobject) { close(); }

/** False when the sound has to be opened again. */
JNI(jboolean, press)(JNIEnv *, jobject, jint kind, jfloat left, jfloat right) {
    if (lost.load()) return false;
    const uint32_t at = written.load(std::memory_order_relaxed);
    if (at - taken.load(std::memory_order_acquire) >= STALLED) {
        lost.store(true);
        return false;
    }
    queue[at % QUEUE] = {kind % KINDS, left, right};
    written.store(at + 1, std::memory_order_release);
    return true;
}
