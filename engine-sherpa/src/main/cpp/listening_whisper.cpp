#include <dlfcn.h>
#include <jni.h>

#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>

#include "sherpa-onnx/c-api/c-api.h"

namespace {
constexpr int kSampleRate = 16000;
constexpr int kMaximumSamples = 12 * kSampleRate;
constexpr int kMaximumSegments = 1024;
constexpr size_t kMaximumTextBytes = 16384;
constexpr char kResultClass[] =
    "io/github/ngoroth/offlinetranslator/sherpa/WhisperWindowNativeResult";

void Fail(JNIEnv *env, const char *message) {
  if (!env->ExceptionCheck()) {
    if (jclass type = env->FindClass("java/lang/IllegalStateException")) {
      env->ThrowNew(type, message);
    }
  }
}

struct LibraryCloser {
  void operator()(void *value) const { dlclose(value); }
};

using Library = std::unique_ptr<void, LibraryCloser>;

Library OpenLibrary() {
  Library library(dlopen("libsherpa-onnx-c-api.so", RTLD_NOW | RTLD_LOCAL));
  if (!library) throw std::runtime_error("Missing packaged Sherpa C API");
  return library;
}

template <typename Function>
Function Bind(void *library, const char *name) {
  auto symbol = dlsym(library, name);
  if (!symbol) throw std::runtime_error(name);
  return reinterpret_cast<Function>(symbol);
}

struct Api {
  Library library = OpenLibrary();
#define BIND(field, name) decltype(&name) field = Bind<decltype(&name)>(library.get(), #name)
  BIND(create, SherpaOnnxCreateOfflineRecognizer);
  BIND(destroy, SherpaOnnxDestroyOfflineRecognizer);
  BIND(create_stream, SherpaOnnxCreateOfflineStream);
  BIND(destroy_stream, SherpaOnnxDestroyOfflineStream);
  BIND(set_option, SherpaOnnxOfflineStreamSetOption);
  BIND(accept, SherpaOnnxAcceptWaveformOffline);
  BIND(decode, SherpaOnnxDecodeOfflineStream);
  BIND(result, SherpaOnnxGetOfflineStreamResult);
  BIND(destroy_result, SherpaOnnxDestroyOfflineRecognizerResult);
#undef BIND
};

struct Recognizer {
  Api api;
  std::unique_ptr<const SherpaOnnxOfflineRecognizer,
                  decltype(&SherpaOnnxDestroyOfflineRecognizer)> native{nullptr, api.destroy};
  std::string candidates;
};

std::string ReadBytes(JNIEnv *env, jbyteArray bytes) {
  auto size = env->GetArrayLength(bytes);
  std::string result(size, '\0');
  env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte *>(result.data()));
  if (env->ExceptionCheck() || result.empty() || result.find('\0') != std::string::npos) {
    throw std::runtime_error("Invalid Whisper path or language candidates");
  }
  return result;
}

jbyteArray CopyUtf8(JNIEnv *env, const char *text) {
  if (!text) throw std::runtime_error("Missing Whisper text");
  const size_t bytes = strnlen(text, kMaximumTextBytes + 1);
  if (bytes > kMaximumTextBytes) throw std::runtime_error("Whisper text exceeds the bridge limit");
  auto result = env->NewByteArray(static_cast<jsize>(bytes));
  if (!result) throw std::runtime_error("Unable to allocate Whisper text");
  if (bytes) {
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes),
                            reinterpret_cast<const jbyte *>(text));
  }
  if (env->ExceptionCheck()) throw std::runtime_error("Unable to copy Whisper text");
  return result;
}

jfloatArray CopyFloats(JNIEnv *env, const float *values, int count) {
  auto result = env->NewFloatArray(count);
  if (!result) throw std::runtime_error("Unable to allocate Whisper times");
  env->SetFloatArrayRegion(result, 0, count, values);
  if (env->ExceptionCheck()) throw std::runtime_error("Unable to copy Whisper times");
  return result;
}

jobject CopyResult(JNIEnv *env, const SherpaOnnxOfflineRecognizerResult &result) {
  const int count = result.segment_count;
  const bool has_arrays = result.segment_timestamps && result.segment_durations && result.segment_texts_arr;
  const bool any_array = result.segment_timestamps || result.segment_durations || result.segment_texts_arr;
  if (count < 0 || count > kMaximumSegments || (count > 0 ? !has_arrays : any_array)) {
    throw std::runtime_error("Inconsistent Whisper segment arrays");
  }
  auto type = env->FindClass(kResultClass);
  if (!type) return nullptr;
  auto initialize = env->GetMethodID(type, "<init>", "([B[B[F[F[[BZ)V");
  if (!initialize) return nullptr;
  auto text = CopyUtf8(env, result.text);
  auto lang = CopyUtf8(env, result.lang);
  jfloatArray starts = nullptr;
  jfloatArray durations = nullptr;
  jobjectArray texts = nullptr;
  if (count > 0) {
    starts = CopyFloats(env, result.segment_timestamps, count);
    durations = CopyFloats(env, result.segment_durations, count);
    auto byte_array = env->FindClass("[B");
    if (!byte_array) return nullptr;
    texts = env->NewObjectArray(count, byte_array, nullptr);
    if (!texts) return nullptr;
    for (int i = 0; i < count; ++i) {
      auto span = CopyUtf8(env, result.segment_texts_arr[i]);
      env->SetObjectArrayElement(texts, i, span);
      env->DeleteLocalRef(span);
      if (env->ExceptionCheck()) return nullptr;
    }
  }
  return env->NewObject(type, initialize, text, lang, starts, durations, texts,
                        static_cast<jboolean>(result.timestamps != nullptr));
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_ngoroth_offlinetranslator_sherpa_WhisperWindowNative_open(
    JNIEnv *env, jobject, jbyteArray encoder, jbyteArray decoder, jbyteArray tokens,
    jbyteArray language_candidates) {
  try {
    const auto encoder_path = ReadBytes(env, encoder);
    const auto decoder_path = ReadBytes(env, decoder);
    const auto tokens_path = ReadBytes(env, tokens);
    auto recognizer = std::make_unique<Recognizer>();
    recognizer->candidates = ReadBytes(env, language_candidates);
    SherpaOnnxOfflineRecognizerConfig config{};
    config.feat_config = {kSampleRate, 80};
    config.model_config.whisper = {encoder_path.c_str(), decoder_path.c_str(), "", "transcribe", 300, 0, 1};
    config.model_config.tokens = tokens_path.c_str();
    config.model_config.num_threads = 4;
    config.model_config.provider = "cpu";
    config.decoding_method = "greedy_search";
    recognizer->native.reset(recognizer->api.create(&config));
    if (!recognizer->native) throw std::runtime_error("Unable to create Listening Whisper recognizer");
    return reinterpret_cast<jlong>(recognizer.release());
  } catch (const std::exception &failure) {
    Fail(env, failure.what());
    return 0;
  }
}

extern "C" JNIEXPORT jobject JNICALL
Java_io_github_ngoroth_offlinetranslator_sherpa_WhisperWindowNative_decode(
    JNIEnv *env, jobject, jlong handle, jfloatArray samples, jint count) {
  try {
    if (count <= 0 || count > kMaximumSamples || count > env->GetArrayLength(samples)) {
      throw std::runtime_error("Invalid Whisper window size");
    }
    const auto &recognizer = *reinterpret_cast<Recognizer *>(handle);
    const auto &api = recognizer.api;
    std::unique_ptr<const SherpaOnnxOfflineStream, decltype(api.destroy_stream)> stream(
        api.create_stream(recognizer.native.get()), api.destroy_stream);
    if (!stream) throw std::runtime_error("Unable to create Listening Whisper stream");
    api.set_option(stream.get(), "language_candidates", recognizer.candidates.c_str());
    auto *waveform = env->GetFloatArrayElements(samples, nullptr);
    if (!waveform) return nullptr;
    try {
      api.accept(stream.get(), kSampleRate, waveform, count);
    } catch (...) {
      env->ReleaseFloatArrayElements(samples, waveform, JNI_ABORT);
      throw;
    }
    env->ReleaseFloatArrayElements(samples, waveform, JNI_ABORT);
    api.decode(recognizer.native.get(), stream.get());
    std::unique_ptr<const SherpaOnnxOfflineRecognizerResult, decltype(api.destroy_result)> result(
        api.result(stream.get()), api.destroy_result);
    if (!result) throw std::runtime_error("Missing Listening Whisper result");
    return CopyResult(env, *result);
  } catch (const std::exception &failure) {
    Fail(env, failure.what());
    return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_ngoroth_offlinetranslator_sherpa_WhisperWindowNative_release(
    JNIEnv *, jobject, jlong handle) {
  delete reinterpret_cast<Recognizer *>(handle);
}
