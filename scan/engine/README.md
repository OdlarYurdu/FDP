# The engine of the scanner

`libscan.so` runs the six models of the scanner. It is [ONNX Runtime](https://github.com/microsoft/onnxruntime) 1.32.0, built from its unchanged sources with only what these models need, and one small door to it for the app (`scan.cc`): open a model, run it, close it.

| `libonnxruntime.so` or `libscan.so`, MB | official 1.28.0 | official 1.32.0 | this |
|---|---|---|---|
| arm64-v8a | 28.6 | 36.3 | 3.5 |
| armeabi-v7a | 20.4 | 25.8 | 2.0 |
| x86_64 | 34.6 | 45.0 | 3.7 |

What it does not have:

- **Telemetry.** The official package 1.32.0 for Android has it, and brings the internet permission along for it. Here it is not compiled at all.
- **A way to the network or to other code.** It imports no function for sockets or for starting programs, and `scan.cc` puts empty functions in the place of `dlopen` and `dlsym`, so it cannot load plugins. `.github/inspect.sh` checks this in every APK.
- **Anything to read ONNX files with, and an optimizer.** The models are converted beforehand (`pack.py`) and are read from memory. No file is opened.
- **All other operators.** 31 are left, most of them only for the types that the models have (`ops.config`).

What is built differently for safety: guarded stacks, checked functions of the C library, limits of tables checked in the C++ library, return addresses protected in the compiled code for 64-bit ARM, no part of the file writable and executable at once, the table of imports locked. The weights are locked as well once they are unpacked. Errors come back as exceptions of Java; nothing is written to the log.

## Files

| File | What it is |
|---|---|
| `build.sh` | gets the sources, checks them (`deps.sha256`, and the commit of ONNX Runtime) and builds `app/src/main/jniLibs/*/libscan.so` and `linux/libscan.so` |
| `scan.cmake`, `scan.lds` | add the library to the project of ONNX Runtime and leave only three functions visible |
| `scan.cc`, `model.h` | the library: from Java to ONNX Runtime and back |
| `try.cc`, `compare.py` | ask the small engine and the official one the same questions and compare the answers |
| `pack.py` | makes `app/src/main/assets/scan/*.bin` from `../models/*.onnx` |
| `ops.config` | the operators that the models need |
| `linux/libscan.so` | the same for the unit tests, which run on Linux with a 64-bit Intel or AMD processor |

## Building it

```bash
scan/engine/build.sh arm64-v8a armeabi-v7a x86_64 linux
```

It needs what is listed at the top of `build.sh` and about 20 minutes for each on four processor cores. The files for Android come out the same on every computer, the one for the tests on Ubuntu 24.04. `.github/workflows/engine.yml` builds them again from the sources whenever something here changes, compares them with those in the repository byte by byte, and then their answers with those of the official ONNX Runtime, also on a real ARM processor.

## When a model changes

1. Put it into `../models` and run, in a Python with `requirements.txt`, `python3 scan/engine/pack.py scan/models app/src/main/assets/scan`.
2. If it has other operators, make `ops.config` anew: with `--keep`, `pack.py` leaves the converted models (`*.ort`) beside the others, and `tools/python/create_reduced_build_config.py --format ORT --enable_type_reduction` of ONNX Runtime lists what they need. Then build the engine again. A model with an operator that is missing cannot be opened, and `OnnxRuntimeTest` says so.
