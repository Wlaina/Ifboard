// SPDX-License-Identifier: LGPL-2.1-or-later
// Ifboard 手写识别的 JNI 接口：离线语音已经带了 libonnxruntime.so，这里直接用它跑认字模型，不另外打包。
// 运行时才去找那个库；没编进来的版本 nativeOpen 会返回 0，上层就当不支持。
#include <dlfcn.h>
#include <jni.h>
#include <algorithm>
#include <string>
#include <vector>
#include "onnxruntime/onnxruntime_c_api.h"

namespace {
constexpr int kHeight = 48;

const OrtApi *api() {
  static const OrtApi *a = []() -> const OrtApi * {
    void *lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) return nullptr;
    auto base = reinterpret_cast<const OrtApiBase *(*)()>(dlsym(lib, "OrtGetApiBase"));
    return base ? base()->GetApi(ORT_API_VERSION) : nullptr;
  }();
  return a;
}

struct Engine {
  OrtEnv *env = nullptr;
  OrtSession *session = nullptr;
  OrtMemoryInfo *memory = nullptr;
  std::string input, output;
  ~Engine() {
    if (memory) api()->ReleaseMemoryInfo(memory);
    if (session) api()->ReleaseSession(session);
    if (env) api()->ReleaseEnv(env);
  }
};

bool ok(OrtStatus *s) {
  if (!s) return true;
  api()->ReleaseStatus(s);
  return false;
}

bool open(Engine &e, const char *path, int threads) {
  const OrtApi *a = api();
  if (!ok(a->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "ifbhw", &e.env))) return false;
  OrtSessionOptions *o = nullptr;
  if (!ok(a->CreateSessionOptions(&o))) return false;
  bool done = ok(a->SetIntraOpNumThreads(o, threads)) && ok(a->SetInterOpNumThreads(o, 1)) &&
              ok(a->SetSessionGraphOptimizationLevel(o, ORT_ENABLE_ALL)) &&
              ok(a->AddSessionConfigEntry(o, "session.intra_op.allow_spinning", "0")) &&
              ok(a->CreateSession(e.env, path, o, &e.session));
  a->ReleaseSessionOptions(o);
  if (!done || !ok(a->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &e.memory))) return false;
  OrtAllocator *alloc = nullptr;
  char *name = nullptr;
  if (!ok(a->GetAllocatorWithDefaultOptions(&alloc))) return false;
  if (!ok(a->SessionGetInputName(e.session, 0, alloc, &name))) return false;
  e.input = name;
  ok(a->AllocatorFree(alloc, name));
  if (!ok(a->SessionGetOutputName(e.session, 0, alloc, &name))) return false;
  e.output = name;
  ok(a->AllocatorFree(alloc, name));
  return true;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_org_fcitx_fcitx5_android_ifboard_handwriting_HandwritingEngine_nativeOpen(JNIEnv *env, jobject, jstring path, jint threads) {
  if (!api()) return 0;
  const char *p = env->GetStringUTFChars(path, nullptr);
  auto *e = new Engine();
  bool done = open(*e, p, threads);
  env->ReleaseStringUTFChars(path, p);
  if (!done) {
    delete e;
    return 0;
  }
  return reinterpret_cast<jlong>(e);
}

/**
 * [gray] 是 width × 48 的灰度图（-1 黑 … 1 白），后面不足 padded 宽的部分补 0。
 * 返回每个时间步概率最大的 [top] 个字：编号、概率、编号、概率……；出错返回 null。
 */
extern "C" JNIEXPORT jfloatArray JNICALL
Java_org_fcitx_fcitx5_android_ifboard_handwriting_HandwritingEngine_nativeRun(
    JNIEnv *env, jobject, jlong handle, jfloatArray gray, jint width, jint padded, jint top) {
  auto *e = reinterpret_cast<Engine *>(handle);
  if (!e || width <= 0 || top <= 0 || env->GetArrayLength(gray) < width * kHeight) return nullptr;
  const int w = std::max(width, padded);
  const size_t plane = static_cast<size_t>(w) * kHeight;
  std::vector<float> in(plane * 3, 0.f);
  for (int y = 0; y < kHeight; y++) env->GetFloatArrayRegion(gray, y * width, width, in.data() + static_cast<size_t>(y) * w);
  std::copy_n(in.data(), plane, in.data() + plane);
  std::copy_n(in.data(), plane, in.data() + plane * 2);

  const OrtApi *a = api();
  const int64_t shape[] = {1, 3, kHeight, w};
  OrtValue *x = nullptr, *y = nullptr;
  if (!ok(a->CreateTensorWithDataAsOrtValue(e->memory, in.data(), in.size() * sizeof(float), shape, 4,
                                            ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &x))) return nullptr;
  const char *inputs[] = {e->input.c_str()}, *outputs[] = {e->output.c_str()};
  const OrtValue *xs[] = {x};
  bool done = ok(a->Run(e->session, nullptr, inputs, xs, 1, outputs, 1, &y));
  a->ReleaseValue(x);
  if (!done) return nullptr;

  jfloatArray result = nullptr;
  OrtTensorTypeAndShapeInfo *info = nullptr;
  float *p = nullptr;
  int64_t dims[3] = {0, 0, 0};
  size_t rank = 0;
  if (ok(a->GetTensorTypeAndShape(y, &info))) {
    if (ok(a->GetDimensionsCount(info, &rank)) && rank == 3 && ok(a->GetDimensions(info, dims, 3)) &&
        ok(a->GetTensorMutableData(y, reinterpret_cast<void **>(&p))) && dims[2] >= top) {
      const int steps = static_cast<int>(dims[1]), classes = static_cast<int>(dims[2]);
      std::vector<float> out(static_cast<size_t>(steps) * top * 2);
      std::vector<int> index(classes);
      for (int t = 0; t < steps; t++) {
        const float *row = p + static_cast<size_t>(t) * classes;
        for (int i = 0; i < classes; i++) index[i] = i;
        std::partial_sort(index.begin(), index.begin() + top, index.end(), [row](int l, int r) { return row[l] > row[r]; });
        for (int i = 0; i < top; i++) {
          out[(static_cast<size_t>(t) * top + i) * 2] = static_cast<float>(index[i]);
          out[(static_cast<size_t>(t) * top + i) * 2 + 1] = row[index[i]];
        }
      }
      result = env->NewFloatArray(static_cast<jsize>(out.size()));
      if (result) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    a->ReleaseTensorTypeAndShapeInfo(info);
  }
  a->ReleaseValue(y);
  return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_ifboard_handwriting_HandwritingEngine_nativeClose(JNIEnv *, jobject, jlong handle) {
  delete reinterpret_cast<Engine *>(handle);
}
