// try MODEL IN OUT THREADS TIMES D0 D1 ... : runs a model without Java. IN: floats as they are in memory; OUT: rank, dimensions (int32) and floats
#include <chrono>
#include <cstdio>
#include <fstream>
#include <iterator>
#include "model.h"
#ifdef __ANDROID__
extern "C" int __android_log_print(int, const char*, const char*, ...) { return 0; }
extern "C" int __android_log_write(int, const char*, const char*) { return 0; }
#endif
static std::vector<uint8_t> read(const char* name) { std::ifstream f(name, std::ios::binary); return {std::istreambuf_iterator<char>(f), {}}; }
static long status(const char* key) { std::ifstream f("/proc/self/status"); std::string l; while (std::getline(f, l)) if (!l.rfind(key, 0)) return std::atol(l.c_str() + std::strlen(key)); return 0; }
int main(int n, char** a) {
  try {
    using T = std::chrono::steady_clock; auto ms = [](T::time_point s) { return std::chrono::duration<double, std::milli>(T::now() - s).count(); };
    const auto file = read(a[1]); const auto in = read(a[2]); const int times = std::atoi(a[5]);
    std::vector<int64_t> shape; for (int i = 6; i < n; ++i) shape.push_back(std::atol(a[i]));
    const long before = status("VmRSS:");
    auto t = T::now(); fdp::Model model(file.data(), file.size(), std::atoi(a[4])); const double open = ms(t);
    const long opened = status("VmRSS:");
    OrtValue x = fdp::Model::input(shape); auto* tensor = x.GetMutable<onnxruntime::Tensor>();
    if (tensor->SizeInBytes() != in.size()) throw std::invalid_argument("input size");
    std::memcpy(tensor->MutableDataRaw(), in.data(), in.size());
    double best = 1e9, sum = 0; OrtValue y;
    for (int i = 0; i < times; ++i) { t = T::now(); y = model.run(x); const double d = ms(t); best = std::min(best, d); sum += d; }
    const auto& r = y.Get<onnxruntime::Tensor>(); std::ofstream o(a[3], std::ios::binary);
    std::vector<int32_t> head{static_cast<int32_t>(r.Shape().NumDimensions())}; for (auto d : r.Shape().GetDims()) head.push_back(static_cast<int32_t>(d));
    o.write(reinterpret_cast<const char*>(head.data()), head.size() * 4); o.write(static_cast<const char*>(r.DataRaw()), r.SizeInBytes());
    std::printf("open %.1f ms, run best %.1f mean %.1f ms, memory of the open model %ld KB, most %ld KB\n", open, best, sum / times, opened - before, status("VmHWM:"));
  } catch (const std::exception& e) { std::printf("ERROR %s\n", e.what()); return 1; }
}
