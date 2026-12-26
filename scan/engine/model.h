// A model of the scanner in ONNX Runtime: opened from memory, run, closed. Nothing else of ONNX Runtime is used.
#pragma once

#include <sys/mman.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <memory>
#include <new>
#include <stdexcept>
#include <string>
#include <vector>

#include "core/common/logging/isink.h"
#include "core/common/logging/logging.h"
#include "core/framework/tensor.h"
#include "core/session/environment.h"
#include "core/session/inference_session.h"
#include "core/session/onnxruntime_session_options_config_keys.h"

namespace fdp {

inline void check(const onnxruntime::common::Status& status) {
  if (!status.IsOK()) throw std::runtime_error(status.ErrorMessage());
}

/** Reads a file in memory from the front to the back and never beyond its end. */
class Reader {
 public:
  Reader(const uint8_t* data, size_t size) : at_(data), left_(size) {}

  /** The next [count] things of [size] bytes. */
  const uint8_t* take(size_t count, size_t size = 1) {
    if (count > left_ / size) throw std::invalid_argument("the model is cut off");
    const uint8_t* start = at_;
    at_ += count * size;
    left_ -= count * size;
    return start;
  }

  uint32_t number() {
    uint32_t value;
    std::memcpy(&value, take(sizeof value), sizeof value);
    return value;
  }

  size_t left() const { return left_; }

 private:
  const uint8_t* at_;
  size_t left_;
};

/**
 * A model as ONNX Runtime wants it. The file (written by pack.py) keeps the big tables of weights as 8-bit numbers
 * with a scale for every channel; here they become floats again.
 */
class Weights {
 public:
  Weights(const uint8_t* file, size_t length) {
    Reader in(file, length);
    if (in.number() != 0x4d504446) throw std::invalid_argument("this is not a model of FDP");
    size_ = in.number();
    // Nothing in the app comes near this; a damaged file must not ask for gigabytes.
    if (size_ == 0 || size_ > (256u << 20)) throw std::invalid_argument("the size of the model is wrong");
    void* memory = mmap(nullptr, size_, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (memory == MAP_FAILED) throw std::bad_alloc();
    data_ = static_cast<uint8_t*>(memory);
    try {
      fill(in);
      // From here on nobody can change the weights, not even by mistake.
      if (mprotect(data_, size_, PROT_READ) != 0) throw std::runtime_error("the model cannot be locked");
    } catch (...) {
      munmap(data_, size_);
      throw;
    }
  }

  ~Weights() { munmap(data_, size_); }
  Weights(const Weights&) = delete;
  Weights& operator=(const Weights&) = delete;

  const uint8_t* data() const { return data_; }
  size_t size() const { return size_; }

 private:
  void fill(Reader& in) {
    size_t done = 0;
    const auto copy = [&](size_t end) {
      std::memcpy(data_ + done, in.take(end - done), end - done);
      done = end;
    };
    for (uint32_t tables = in.number(); tables > 0; --tables) {
      // A table begins at [start] and has [count] numbers; the scale changes after every [run] of them.
      const size_t start = in.number(), count = in.number(), channels = in.number(), run = in.number();
      if (start < done || start % alignof(float) != 0 || start > size_ || count > (size_ - start) / sizeof(float) ||
          channels == 0 || run == 0 || run > count) {
        throw std::invalid_argument("a table of the model is wrong");
      }
      copy(start);
      const uint8_t* scales = in.take(channels, sizeof(float));
      const auto* numbers = reinterpret_cast<const int8_t*>(in.take(count));
      auto* out = reinterpret_cast<float*>(data_ + start);
      for (size_t i = 0; i < count;) {
        float scale;
        std::memcpy(&scale, scales + i / run % channels * sizeof scale, sizeof scale);
        for (const size_t end = std::min(count, i + run); i < end; ++i) out[i] = numbers[i] * scale;
      }
      done = start + count * sizeof(float);
    }
    copy(size_);
    if (in.left() != 0) throw std::invalid_argument("the model is too long");
  }

  uint8_t* data_ = nullptr;
  size_t size_ = 0;
};

class Model {
 public:
  Model(const uint8_t* file, size_t length, int threads) : weights_(file, length), session_(options(threads), environment()) {
    check(session_.Load(weights_.data(), static_cast<int>(weights_.size())));
    check(session_.Initialize());
    const auto [inputs_status, inputs] = session_.GetModelInputs();
    check(inputs_status);
    const auto [outputs_status, outputs] = session_.GetModelOutputs();
    check(outputs_status);
    if (inputs->size() != 1 || outputs->size() != 1) throw std::invalid_argument("a model has one input and one output");
    input_[0] = inputs->front()->Name();
    output_[0] = outputs->front()->Name();
  }

  /** An empty input of the given shape, to be filled by the caller. */
  static OrtValue input(const std::vector<int64_t>& shape) {
    OrtValue value;
    onnxruntime::Tensor::InitOrtValue(onnxruntime::DataTypeImpl::GetType<float>(), onnxruntime::TensorShape(shape),
                                      onnxruntime::CPUAllocator::DefaultInstance(), value);
    return value;
  }

  /** Can be called from several threads. */
  OrtValue run(const OrtValue& input) {
    std::vector<OrtValue> result;
    check(session_.Run(onnxruntime::RunOptions(), input_, gsl::make_span(&input, 1), output_, &result, nullptr));
    if (result.size() != 1 || !result[0].IsTensor() || !result[0].Get<onnxruntime::Tensor>().IsDataType<float>()) {
      throw std::runtime_error("the answer of the model is not a table of floats");
    }
    return std::move(result[0]);
  }

 private:
  /** Errors come back to the caller. Nothing is written to the log of the phone. */
  class Silent : public onnxruntime::logging::ISink {
    void SendImpl(const onnxruntime::logging::Timestamp&, const std::string&, const onnxruntime::logging::Capture&) override {}
  };

  /** One for all models. It is never taken down: threads may still need it while the process ends. */
  static const onnxruntime::Environment& environment() {
    static const onnxruntime::Environment* const shared = [] {
      using namespace onnxruntime::logging;
      static const std::string name = "fdp";
      std::unique_ptr<onnxruntime::Environment> made;
      check(onnxruntime::Environment::Create(std::make_unique<LoggingManager>(
          std::make_unique<Silent>(), Severity::kFATAL, true, LoggingManager::InstanceType::Default, &name), made));
      return made.release();
    }();
    return *shared;
  }

  static onnxruntime::SessionOptions options(int threads) {
    onnxruntime::SessionOptions options;
    options.intra_op_param.thread_pool_size = threads;
    // Memory goes back to the system after every use: the phone needs it for the pictures.
    options.enable_cpu_mem_arena = false;
    options.enable_mem_pattern = false;
    // The weights stay where they are instead of being copied.
    check(options.config_options.AddConfigEntry(kOrtSessionOptionsConfigUseORTModelBytesDirectly, "1"));
    check(options.config_options.AddConfigEntry(kOrtSessionOptionsConfigUseORTModelBytesForInitializers, "1"));
    return options;
  }

  const Weights weights_;
  onnxruntime::InferenceSession session_;
  std::string input_[1], output_[1];
};

}  // namespace fdp
