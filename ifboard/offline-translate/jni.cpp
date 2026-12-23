// SPDX-License-Identifier: MPL-2.0
// Ifboard 离线翻译的 JNI 接口：建模型、翻译、释放。
#include <jni.h>
#include <future>
#include <memory>
#include <string>
#include "common/logging.h"
#include "translator/parser.h"
#include "translator/response.h"
#include "translator/service.h"
#include "translator/translation_model.h"

using namespace marian::bergamot;

namespace {
// 库里的日志器按名字登记，一个进程只能有一个 service，几个模型共用它；都放掉时一起放掉
std::weak_ptr<BlockingService> shared;

std::shared_ptr<BlockingService> service() {
  auto s = shared.lock();
  if (!s) {
    BlockingService::Config c;
    c.cacheSize = 256;
    c.logger.level = "off";
    shared = s = std::make_shared<BlockingService>(c);
  }
  return s;
}

struct Engine {
  std::shared_ptr<BlockingService> service;
  std::shared_ptr<TranslationModel> model;
  Engine(std::shared_ptr<BlockingService> s, const std::string &yaml)
      : service(std::move(s)),
        model(std::make_shared<TranslationModel>(parseOptionsFromString(yaml, /*validate=*/false), MemoryBundle{})) {}
};

std::string str(JNIEnv *env, jbyteArray a) {
  std::string s(env->GetArrayLength(a), '\0');
  env->GetByteArrayRegion(a, 0, (jsize)s.size(), reinterpret_cast<jbyte *>(&s[0]));
  return s;
}

void fail(JNIEnv *env, const char *what) {
  env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), what);
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_org_fcitx_fcitx5_android_ifboard_translate_OfflineTranslator_nativeLoad(JNIEnv *env, jclass, jbyteArray yaml) {
  try {
    // 库遇到坏模型默认直接 abort，会把整个输入法带崩；改成抛异常，交给上层提示
    marian::setThrowExceptionOnAbort(true);
    return reinterpret_cast<jlong>(new Engine(service(), str(env, yaml)));
  } catch (const std::exception &e) {
    fail(env, e.what());
  } catch (...) {
    fail(env, "unknown");
  }
  return 0;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_ifboard_translate_OfflineTranslator_nativeTranslate(JNIEnv *env, jclass, jlong h, jbyteArray text) {
  try {
    auto *e = reinterpret_cast<Engine *>(h);
    auto out = e->service->translateMultiple(e->model, {str(env, text)}, {ResponseOptions()});
    const std::string &t = out.at(0).target.text;
    jbyteArray r = env->NewByteArray((jsize)t.size());
    if (r) env->SetByteArrayRegion(r, 0, (jsize)t.size(), reinterpret_cast<const jbyte *>(t.data()));
    return r;
  } catch (const std::exception &ex) {
    fail(env, ex.what());
  } catch (...) {
    fail(env, "unknown");
  }
  return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_org_fcitx_fcitx5_android_ifboard_translate_OfflineTranslator_nativeRelease(JNIEnv *, jclass, jlong h) {
  delete reinterpret_cast<Engine *>(h);
}
