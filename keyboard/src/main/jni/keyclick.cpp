/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Plays the key sounds on Android's fastest audio path. The stream runs while someone types, so a key only has to leave
 * a note for the next few milliseconds of sound: no loading, no waking up, no going through another app.
 */
#include <aaudio/AAudio.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <ctime>
#include <dlfcn.h>

#include "keyclick_sounds.h"

namespace {

using namespace keyclick;

constexpr int VOICES = 12; // more than anyone's fingers, so no sound cuts off another
constexpr uint32_t QUEUE = 32;
/** Nobody presses this many keys in the few milliseconds between two takes, so the sound has stopped without a word. */
constexpr uint32_t STALLED = 8;
constexpr int MOST_BURSTS = 6;
/** A longer wait than this can be heard, so a phone with big bursts gets fewer of them. */
constexpr int MOST_WAIT_MS = 16;
/** While the sound starts the phone is often late once or twice, which says nothing about the time after. */
constexpr int STARTING = 20;

struct Press {
    int kind;
    float left, right;
    int64_t touched, pressed; // when the finger came down (0 if unknown) and when the keyboard asked for the sound
};

struct Voice {
    const Sound *sound = nullptr;
    int at = 0;
    float left = 0, right = 0;
};

Sound sounds[KINDS];
int rendered = -1, renderedRate = 0; // what is in sounds
Voice voices[VOICES];
Press queue[QUEUE];
std::atomic<uint32_t> written{0}, taken{0}; // one thread writes presses, the audio thread takes them
std::atomic<bool> lost{false};
int32_t late = 0; // only touched by the audio thread, and while there is none
int asked = 0; // how often the phone wanted sound since it started, for the audio thread

/** What really happened, for "Copy report". Times in microseconds. */
struct Times {
    std::atomic<int64_t> count{0}, sum{0}, most{0};
    void add(int64_t nanos) {
        const int64_t micros = nanos / 1000;
        if (micros < 0 || micros > 3000000) return; // the phone doesn't know yet
        count.fetch_add(1, std::memory_order_relaxed);
        sum.fetch_add(micros, std::memory_order_relaxed);
        if (micros > most.load(std::memory_order_relaxed)) most.store(micros, std::memory_order_relaxed);
    }
};
Times touchToApp, appToSpeaker, touchToSpeaker;
std::atomic<int> atRate{0}, burstSize{0}, bufferSize{0}, misses{0}, deviceId{0}, opened{0};
std::atomic<bool> lowLatency{false}, exclusive{false}, direct{false};

int64_t now() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);
    return time.tv_sec * 1000000000LL + time.tv_nsec;
}

/** When the sound that is written next comes out of the phone, or 0 if the phone can't tell. */
int64_t heardAt(AAudioStream *playing) {
    int64_t frame = 0, time = 0;
    if (AAudioStream_getTimestamp(playing, CLOCK_MONOTONIC, &frame, &time) != AAUDIO_OK) return 0;
    return time + (AAudioStream_getFramesWritten(playing) - frame) * 1000000000LL / AAudioStream_getSampleRate(playing);
}

/** Whether the app writes straight into the memory the speaker reads. Android has this, but tells only when asked by name. */
bool isDirect(AAudioStream *of) {
    static const auto ask = reinterpret_cast<bool (*)(AAudioStream *)>(dlsym(RTLD_DEFAULT, "AAudioStream_isMMapUsed"));
    return ask && ask(of);
}

AAudioStream *stream = nullptr; // only touched by the thread that opens, pauses and closes

aaudio_data_callback_result_t fill(AAudioStream *playing, void *, void *data, int32_t frames) {
    // the phone was too busy to ask in time, which swallows clicks: keep a little more ready
    const int32_t missed = AAudioStream_getXRunCount(playing);
    if (asked < STARTING) {
        asked++;
        late = missed;
    } else if (missed > late) {
        late = missed;
        const int32_t burst = AAudioStream_getFramesPerBurst(playing);
        const int32_t size = AAudioStream_getBufferSizeInFrames(playing);
        const int32_t most = std::max(burst * 2, AAudioStream_getSampleRate(playing) * MOST_WAIT_MS / 1000);
        if (size + burst <= std::min(burst * MOST_BURSTS, most)) AAudioStream_setBufferSizeInFrames(playing, size + burst);
    }
    auto *out = static_cast<float *>(data);
    std::fill(out, out + frames * 2, 0.0f);
    const uint32_t end = written.load(std::memory_order_acquire);
    uint32_t next = taken.load(std::memory_order_relaxed);
    if (next != end) {
        const int64_t heard = heardAt(playing);
        for (uint32_t i = next; heard && i != end; i++) {
            const Press &press = queue[i % QUEUE];
            appToSpeaker.add(heard - press.pressed);
            if (press.touched) touchToSpeaker.add(heard - press.touched);
        }
        bufferSize.store(AAudioStream_getBufferSizeInFrames(playing), std::memory_order_relaxed);
        misses.store(missed, std::memory_order_relaxed);
    }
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

bool open(int style, bool fast, int usage) {
    close();
    lost.store(false);
    late = 0;
    asked = 0;
    taken.store(written.load()); // whatever is left over is long past
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    // no sample rate: the phone's own is the only one with a fast way to the speaker
    AAudioStreamBuilder_setPerformanceMode(builder, fast ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY : AAUDIO_PERFORMANCE_MODE_NONE);
    AAudioStreamBuilder_setSharingMode(builder, fast ? AAUDIO_SHARING_MODE_EXCLUSIVE : AAUDIO_SHARING_MODE_SHARED); // shared if it's taken
    AAudioStreamBuilder_setUsage(builder, usage); // which of the phone's volumes it follows, and which way it takes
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
    if (rendered != style || renderedRate != rate)
        for (int kind = 0; kind < KINDS; kind++) {
            render(style, kind, sounds[kind]);
            fit(sounds[kind], rate);
        }
    rendered = style;
    renderedRate = rate;
    atRate.store(rate);
    burstSize.store(AAudioStream_getFramesPerBurst(stream));
    bufferSize.store(AAudioStream_getBufferSizeInFrames(stream));
    deviceId.store(AAudioStream_getDeviceId(stream));
    lowLatency.store(AAudioStream_getPerformanceMode(stream) == AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    exclusive.store(AAudioStream_getSharingMode(stream) == AAUDIO_SHARING_MODE_EXCLUSIVE);
    direct.store(isDirect(stream));
    opened.fetch_add(1);
    return true;
}

} // namespace

#define JNI(result, name) extern "C" JNIEXPORT result JNICALL Java_helium314_keyboard_latin_sound_KeyClick_##name

JNI(jboolean, open)(JNIEnv *, jobject, jint style, jboolean fast, jint usage) { return open(style, fast, usage); }

/** The sound itself, for Android's own player. */
JNI(jshortArray, samples)(JNIEnv *env, jobject, jint style, jint kind) {
    static Sound sound; // too big for the stack, and only one thread asks
    render(style, kind % KINDS, sound);
    jshortArray result = env->NewShortArray(sound.length);
    if (result) env->SetShortArrayRegion(result, 0, sound.length, sound.samples);
    return result;
}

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
JNI(jboolean, press)(JNIEnv *, jobject, jint kind, jfloat left, jfloat right, jlong touchedMs) {
    if (lost.load()) return false;
    const int64_t touched = touchedMs * 1000000LL, pressed = now();
    const uint32_t at = written.load(std::memory_order_relaxed);
    if (at - taken.load(std::memory_order_acquire) >= STALLED) {
        lost.store(true);
        return false;
    }
    queue[at % QUEUE] = {kind % KINDS, left, right, touched, pressed};
    if (touched) touchToApp.add(pressed - touched);
    written.store(at + 1, std::memory_order_release);
    return true;
}

namespace {

int write(char *out, size_t size, const char *name, const Times &times) {
    const int64_t count = times.count.load();
    if (!count) return snprintf(out, size, ", %s unknown", name);
    return snprintf(out, size, ", %s %.1f ms, longest %.0f", name, times.sum.load() / 1000.0 / count, times.most.load() / 1000.0);
}

aaudio_data_callback_result_t silence(AAudioStream *playing, void *heard, void *data, int32_t frames) {
    std::fill_n(static_cast<float *>(data), frames * 2, 0.0f);
    const int64_t at = heardAt(playing);
    if (at) static_cast<std::atomic<int64_t> *>(heard)->store(at - now());
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

} // namespace

/** How the sound went since the app started, for "Copy report". It has numbers only, never what was typed. */
JNI(jstring, facts)(JNIEnv *env, jobject) {
    char text[600];
    const int rate = std::max(1, atRate.load());
    int at = snprintf(text, sizeof(text), "%s, %s, %s, %d Hz, step %.1f ms, buffer %.1f ms, %d late, opened %d times",
        lowLatency.load() ? "fast" : "ordinary", exclusive.load() ? "own" : "shared", direct.load() ? "direct" : "mixed",
        atRate.load(), burstSize.load() * 1000.0 / rate, bufferSize.load() * 1000.0 / rate, misses.load(), opened.load());
    at += write(text + at, sizeof(text) - at, "touch to app", touchToApp);
    at += write(text + at, sizeof(text) - at, "app to speaker", appToSpeaker);
    write(text + at, sizeof(text) - at, "touch to speaker", touchToSpeaker);
    return env->NewStringUTF(text);
}

JNI(jint, device)(JNIEnv *, jobject) { return deviceId.load(); }

/** Plays silence for a moment to see how long sound of this kind takes to the speaker. In microseconds, or -1. */
JNI(jint, measure)(JNIEnv *, jobject, jint usage) {
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return -1;
    std::atomic<int64_t> heard{-1};
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setUsage(builder, usage);
    AAudioStreamBuilder_setDataCallback(builder, silence, &heard);
    AAudioStream *trial = nullptr;
    const aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &trial);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) return -1;
    AAudioStream_setBufferSizeInFrames(trial, AAudioStream_getFramesPerBurst(trial) * 2);
    if (AAudioStream_requestStart(trial) == AAUDIO_OK) {
        const timespec moment{0, 400000000};
        nanosleep(&moment, nullptr);
    }
    AAudioStream_requestStop(trial);
    AAudioStream_close(trial);
    return static_cast<jint>(heard.load() < 0 ? -1 : heard.load() / 1000);
}
