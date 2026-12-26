#!/usr/bin/env bash
# build.sh [arm64-v8a|armeabi-v7a|x86_64|linux]...   Builds libscan.so from the sources of ONNX Runtime and puts it
# where the app (or, for linux, its tests) takes it from. Without a name it builds all four.
# Needs git, curl, cmake 3.28 or newer, ninja, python3 with flatbuffers and the NDK below; for linux clang, g++ 13 and a JDK.
# The files for Android are the same on every computer, to the byte, and the one for linux on Ubuntu 24.04 with its
# packages; .github/workflows/engine.yml checks that.
set -euo pipefail
version=1.32.0
commit=fab30a46491a40f5e4c968b80e8a59acbbb91b53
ndk=$ANDROID_HOME/ndk/30.0.16248370

here=$(cd "$(dirname "$0")" && pwd)
work=${WORK:-$here/build}
source=$work/onnxruntime-$version
mkdir -p "$work/deps"

if [ "$(git -C "$source" rev-parse HEAD 2>/dev/null)" != $commit ]; then
  git init -q "$source"
  git -C "$source" fetch -q --depth 1 https://github.com/microsoft/onnxruntime.git $commit
  git -C "$source" checkout -q --detach FETCH_HEAD
fi
[ -z "$(git -C "$source" status --porcelain)" ] || { echo "The sources in $source were changed." >&2; exit 1; }

cd "$work/deps"
while read -r _ path; do
  [ -f "$path" ] || curl -fsSL --retry 5 --create-dirs -o "$path" "https://$path"
done < "$here/deps.sha256"
sha256sum --quiet --check "$here/deps.sha256"

for abi in "${@:-arm64-v8a armeabi-v7a x86_64 linux}"; do for abi in $abi; do
  out=$work/$abi
  python3 "$source/tools/ci_build/reduce_op_kernels.py" "$here/ops.config" --enable_type_reduction --cmake_build_dir "$out"
  # Nothing of the folder it was built in stays in the file. As variables, because options of CMake would take the place of what the
  # NDK sets for safety (checked functions of the C library, guarded stacks). The C++ library checks the limits of its tables, too.
  export CFLAGS="-ffile-prefix-map=$source=. -ffile-prefix-map=$out=. -ffile-prefix-map=$here=."
  [ "$abi" != arm64-v8a ] || CFLAGS+=" -mbranch-protection=standard"
  export CXXFLAGS="$CFLAGS -D_LIBCPP_HARDENING_MODE=_LIBCPP_HARDENING_MODE_FAST -D_GLIBCXX_ASSERTIONS"
  if [ "$abi" = linux ]; then
    # The C++ library that Ubuntu 24.04 has for itself, whichever others are installed.
    CXXFLAGS+=" --gcc-install-dir=/usr/lib/gcc/x86_64-linux-gnu/13"
    java=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
    target=(-DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ -DCMAKE_POSITION_INDEPENDENT_CODE=ON "-DSCAN_JNI=$java/include;$java/include/linux")
    to=$here/linux
  else
    target=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-31 -DANDROID_USE_LEGACY_TOOLCHAIN_FILE=false)
    to=$here/../../app/src/main/jniLibs/$abi
  fi
  options=(
    # Only what runs models that are already converted: it refuses files of ONNX, and has no optimizer and no plugins.
    -Donnxruntime_MINIMAL_BUILD=ON -DONNX_MINIMAL_BUILD=ON -Donnxruntime_BUILD_SHARED_LIB=OFF -Donnxruntime_BUILD_UNIT_TESTS=OFF
    # Of the operators only those in ops.config, only for the types that the models have.
    -Donnxruntime_REDUCED_OPS_BUILD=ON -Donnxruntime_DISABLE_ML_OPS=ON -Donnxruntime_DISABLE_GENERATION_OPS=ON -Donnxruntime_BUILD_OPSCHEMA_LIB=OFF
    -Donnxruntime_DISABLE_SPARSE_TENSORS=ON -Donnxruntime_DISABLE_OPTIONAL_TYPE=ON -Donnxruntime_DISABLE_STRING_TYPE=ON
    -Donnxruntime_DISABLE_FLOAT8_TYPES=ON -Donnxruntime_DISABLE_FLOAT4_TYPES=ON -Donnxruntime_ENABLE_CPU_FP16_OPS=OFF
    # It tells nobody anything, reads nothing about the phone and opens no files.
    -Donnxruntime_USE_TELEMETRY=OFF -Donnxruntime_USE_WINDOWS_TELEMETRY=OFF -Donnxruntime_ENABLE_CPUINFO=OFF
    -Donnxruntime_DISABLE_DEVICE_DISCOVERY=ON -Donnxruntime_DISABLE_EXTERNAL_INITIALIZERS=ON
    # An error becomes an exception of Java instead of ending the app.
    -Donnxruntime_DISABLE_EXCEPTIONS=OFF -Donnxruntime_DISABLE_RTTI=ON
  )
  cmake --fresh -S "$source/cmake" -B "$out" -G Ninja -DCMAKE_BUILD_TYPE=Release --compile-no-warning-as-error "${target[@]}" "${options[@]}" \
    -DCMAKE_PROJECT_onnxruntime_INCLUDE="$here/scan.cmake" -Donnxruntime_CMAKE_DEPS_MIRROR_DIR="$work/deps" ${CMAKE_ARGS:-}
  cmake --build "$out" --target scan try
  mkdir -p "$to"
  "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" -o "$to/libscan.so" "$out/libscan.so"
  ls -l "$to/libscan.so"
done; done
