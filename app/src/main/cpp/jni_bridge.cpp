#include "haruka_engine.h"

#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <cstring>
#include <memory>
#include <string>
#include <vector>

#define LOG_TAG "HarukaVulkanJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

void throwRuntime(JNIEnv* env, const std::string& msg) {
  jclass cls = env->FindClass("java/lang/RuntimeException");
  if (cls) env->ThrowNew(cls, msg.c_str());
}

haruka::HarukaEngine* fromHandle(jlong handle) {
  return reinterpret_cast<haruka::HarukaEngine*>(handle);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeCreate(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jModelDir,
    jstring jCachePath,
    jint blocksPerChunk) {
  const char* modelDirChars = env->GetStringUTFChars(jModelDir, nullptr);
  const char* cacheChars = jCachePath ? env->GetStringUTFChars(jCachePath, nullptr) : nullptr;
  std::string modelDir = modelDirChars ? modelDirChars : "";
  std::string cachePath = cacheChars ? cacheChars : "";
  if (modelDirChars) env->ReleaseStringUTFChars(jModelDir, modelDirChars);
  if (cacheChars) env->ReleaseStringUTFChars(jCachePath, cacheChars);

  auto engine = std::make_unique<haruka::HarukaEngine>();
  haruka::HarukaOptions opts;
  opts.blocksPerChunk = blocksPerChunk > 0 ? blocksPerChunk : 2;
  opts.vk.pipelineCachePath = cachePath;
  opts.vk.forceMainQueue = false;
  opts.vk.lowGlobalPriority = false;
  opts.enableProfiling = false;

  haruka::HarukaLoadStats stats;
  std::string err;
  if (!engine->load(modelDir, opts, stats, err)) {
    LOGE("Failed to load Haruka Vulkan engine from %s: %s", modelDir.c_str(), err.c_str());
    throwRuntime(env, err);
    return 0L;
  }

  const auto& vk = engine->vk();
  LOGI("Loaded %s on %s (%s) API %u.%u.%u | fam=%u dedicated=%d sg=%u | "
       "load=%.1fms (vk=%.1f, cfg=%.1f, pipe=%.1f hit=%d, gz=%.1f, deq=%.1f) | "
       "arenas w=%.1fMB a=%.1fMB io=%.1fMB",
       engine->config().name.c_str(),
       vk.deviceName.c_str(),
       vk.driverName.c_str(),
       VK_API_VERSION_MAJOR(vk.apiVersion),
       VK_API_VERSION_MINOR(vk.apiVersion),
       VK_API_VERSION_PATCH(vk.apiVersion),
       vk.queueFamilyIndex,
       vk.usingDedicatedComputeQueue ? 1 : 0,
       vk.subgroupSize,
       stats.totalLoadMs,
       stats.initVkMs,
       stats.parseConfigMs,
       stats.createPipelinesMs,
       stats.pipelineCacheHit ? 1 : 0,
       stats.gunzipMs,
       stats.uploadAndDequantMs,
       stats.weightsArenaBytes / (1024.0 * 1024.0),
       stats.activationsArenaBytes / (1024.0 * 1024.0),
       stats.ioArenaBytes / (1024.0 * 1024.0));

  return reinterpret_cast<jlong>(engine.release());
}

JNIEXPORT jobjectArray JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeGetTags(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle) {
  auto* engine = fromHandle(handle);
  if (!engine) return nullptr;
  const auto& tags = engine->config().tags;
  jclass strCls = env->FindClass("java/lang/String");
  jobjectArray arr = env->NewObjectArray(static_cast<jsize>(tags.size()), strCls, nullptr);
  for (size_t i = 0; i < tags.size(); i++) {
    jstring s = env->NewStringUTF(tags[i].c_str());
    env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
    env->DeleteLocalRef(s);
  }
  return arr;
}

JNIEXPORT jintArray JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeGetCategories(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle) {
  auto* engine = fromHandle(handle);
  if (!engine) return nullptr;
  const auto& cats = engine->config().categories;
  jintArray arr = env->NewIntArray(static_cast<jsize>(cats.size()));
  env->SetIntArrayRegion(arr, 0, static_cast<jsize>(cats.size()),
                         reinterpret_cast<const jint*>(cats.data()));
  return arr;
}

JNIEXPORT jint JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeGetInputSize(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle) {
  auto* engine = fromHandle(handle);
  return engine ? engine->config().imgSize : 448;
}

JNIEXPORT jfloatArray JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeInferBitmap(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jobject bitmap) {
  auto* engine = fromHandle(handle);
  if (!engine) {
    throwRuntime(env, "VulkanHarukaAutoTagger handle is null");
    return nullptr;
  }

  AndroidBitmapInfo info{};
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
    throwRuntime(env, "AndroidBitmap_getInfo failed");
    return nullptr;
  }
  if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
    throwRuntime(env, "Expected RGBA_8888 bitmap");
    return nullptr;
  }

  void* pixels = nullptr;
  if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
    throwRuntime(env, "AndroidBitmap_lockPixels failed");
    return nullptr;
  }

  const uint32_t rowBytes = info.width * 4u;
  const uint8_t* rgbaPtr = static_cast<const uint8_t*>(pixels);
  std::vector<uint8_t> tightCopy;
  if (info.stride != rowBytes) {
    tightCopy.resize(static_cast<size_t>(rowBytes) * info.height);
    for (uint32_t y = 0; y < info.height; y++) {
      std::memcpy(tightCopy.data() + static_cast<size_t>(y) * rowBytes,
                  rgbaPtr + static_cast<size_t>(y) * info.stride,
                  rowBytes);
    }
    rgbaPtr = tightCopy.data();
  }

  std::vector<float> probs;
  haruka::HarukaRunStats stats;
  std::string err;
  bool ok = engine->runRgba(rgbaPtr, static_cast<int>(info.width), static_cast<int>(info.height),
                            probs, stats, err);
  AndroidBitmap_unlockPixels(env, bitmap);

  if (!ok) {
    LOGE("Vulkan Haruka inference failed: %s", err.c_str());
    throwRuntime(env, err);
    return nullptr;
  }

  LOGI("Inferred %ux%u: total=%.1fms (pre=%.1fms [up=%.1f gpu=%.1f], gpuWall=%.1fms, read=%.2fms)",
       info.width, info.height, stats.totalMs,
       stats.preprocessMs, stats.preprocessUploadMs, stats.preprocessGpuMs,
       stats.gpuSubmitWaitMs, stats.readbackMs);

  jfloatArray out = env->NewFloatArray(static_cast<jsize>(probs.size()));
  env->SetFloatArrayRegion(out, 0, static_cast<jsize>(probs.size()), probs.data());
  return out;
}

JNIEXPORT void JNICALL
Java_lt_ongsa_heliotrope_android_data_autotag_VulkanHarukaAutoTagger_nativeDestroy(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle) {
  delete fromHandle(handle);
}

} // extern "C"
