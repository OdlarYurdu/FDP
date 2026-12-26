// The only door between FDP and ONNX Runtime: OnnxRuntime.kt opens a model, runs it and closes it.
#include <jni.h>

#include "model.h"

// ONNX Runtime can load plugins. FDP has none, so these take the place of the functions of the system that load code: with them
// the library has no way to bring anything into the app.
#define INSTEAD extern "C" __attribute__((visibility("hidden")))
INSTEAD void* dlopen(const char*, int) { return nullptr; }
INSTEAD void* dlsym(void*, const char*) { return nullptr; }
INSTEAD int dlclose(void*) { return 0; }
INSTEAD char* dlerror() {
  static char reason[] = "FDP loads no plugins";
  return reason;
}

namespace {

void fail(JNIEnv* env, const char* type, const char* message) {
  if (env->ExceptionCheck()) return;
  if (jclass c = env->FindClass(type)) env->ThrowNew(c, message);
}

/** Runs [work]; what goes wrong in it becomes an exception of Java. */
template <typename Work>
auto guarded(JNIEnv* env, Work work) -> decltype(work()) {
  try {
    return work();
  } catch (const std::bad_alloc&) {
    fail(env, "java/lang/OutOfMemoryError", "no memory for the model");
  } catch (const std::invalid_argument& e) {
    fail(env, "java/lang/IllegalArgumentException", e.what());
  } catch (const std::exception& e) {
    fail(env, "java/lang/IllegalStateException", e.what());
  } catch (...) {
    fail(env, "java/lang/IllegalStateException", "the model failed");
  }
  return {};
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_az_odlaryurdu_fdp_scan_OnnxRuntime_open(JNIEnv* env, jobject, jbyteArray file, jint threads) {
  return guarded(env, [&]() -> jlong {
    if (threads < 1 || threads > 16) throw std::invalid_argument("wrong number of threads");
    std::vector<uint8_t> bytes(static_cast<size_t>(env->GetArrayLength(file)));
    env->GetByteArrayRegion(file, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    return reinterpret_cast<jlong>(new fdp::Model(bytes.data(), bytes.size(), threads));
  });
}

/** Answers { the numbers as float[], their shape as int[] }. */
extern "C" JNIEXPORT jobjectArray JNICALL Java_az_odlaryurdu_fdp_scan_OnnxRuntime_run(JNIEnv* env, jobject, jlong model, jfloatArray numbers, jintArray shape) {
  return guarded(env, [&]() -> jobjectArray {
    const jsize count = env->GetArrayLength(numbers), rank = env->GetArrayLength(shape);
    if (model == 0 || rank < 1 || rank > 8) throw std::invalid_argument("wrong model or shape");
    jint sides[8];
    env->GetIntArrayRegion(shape, 0, rank, sides);
    int64_t product = 1;
    for (jsize i = 0; i < rank; ++i) {
      if (sides[i] < 1 || product > count) throw std::invalid_argument("the shape does not fit the numbers");
      product *= sides[i];
    }
    if (product != count) throw std::invalid_argument("the shape does not fit the numbers");
    OrtValue input = fdp::Model::input(std::vector<int64_t>(sides, sides + rank));
    env->GetFloatArrayRegion(numbers, 0, count, input.GetMutable<onnxruntime::Tensor>()->MutableData<float>());

    const OrtValue answer = reinterpret_cast<fdp::Model*>(model)->run(input);
    const auto& tensor = answer.Get<onnxruntime::Tensor>();
    const auto dims = tensor.Shape().GetDims();
    std::vector<jint> outline(dims.begin(), dims.end());
    const auto size = tensor.Shape().Size();
    if (size > INT32_MAX) throw std::bad_alloc();
    jfloatArray data = env->NewFloatArray(static_cast<jsize>(size));
    jintArray lengths = data ? env->NewIntArray(static_cast<jsize>(outline.size())) : nullptr;
    jclass any = lengths ? env->FindClass("java/lang/Object") : nullptr;
    jobjectArray both = any ? env->NewObjectArray(2, any, nullptr) : nullptr;
    if (!both) return nullptr;
    env->SetFloatArrayRegion(data, 0, static_cast<jsize>(size), tensor.Data<float>());
    env->SetIntArrayRegion(lengths, 0, static_cast<jsize>(outline.size()), outline.data());
    env->SetObjectArrayElement(both, 0, data);
    env->SetObjectArrayElement(both, 1, lengths);
    return both;
  });
}

extern "C" JNIEXPORT void JNICALL Java_az_odlaryurdu_fdp_scan_OnnxRuntime_close(JNIEnv*, jobject, jlong model) {
  delete reinterpret_cast<fdp::Model*>(model);
}
