# Added to the project of ONNX Runtime with CMAKE_PROJECT_onnxruntime_INCLUDE, so that its sources stay as they are. The
# targets are made after everything else, with the settings of ONNX Runtime: these decide how the classes in its headers look.
set(SCAN_DIR ${CMAKE_CURRENT_LIST_DIR})

function(add_scan)
  add_library(scan SHARED ${SCAN_DIR}/scan.cc)
  target_include_directories(scan PRIVATE ${SCAN_JNI})
  target_link_options(scan PRIVATE -Wl,--version-script=${SCAN_DIR}/scan.lds,--no-undefined,--gc-sections,-z,noexecstack,-z,relro,-z,now,-z,start-stop-visibility=hidden)
  add_executable(try ${SCAN_DIR}/try.cc)
  if(ANDROID)
    # Runs without a phone: on a computer with an ARM processor, or in QEMU. There is no log then, see try.cc.
    file(WRITE ${CMAKE_BINARY_DIR}/nothing/liblog.a "!<arch>\n")
    target_link_options(try PRIVATE -static -L${CMAKE_BINARY_DIR}/nothing)
  endif()
  foreach(target scan try)
    foreach(setting INCLUDE_DIRECTORIES COMPILE_DEFINITIONS COMPILE_OPTIONS)
      set_property(TARGET ${target} APPEND PROPERTY ${setting} $<TARGET_PROPERTY:onnxruntime_session,${setting}>)
    endforeach()
    target_link_libraries(${target} PRIVATE onnxruntime)
  endforeach()
endfunction()
cmake_language(DEFER CALL add_scan)
