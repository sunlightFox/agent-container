LOCAL_PATH := $(call my-dir)

# Dobby 预编译静态库上游只提供 ARM 两架构；x86/x86_64 不链接 Dobby
# （全工程仅 VirtualSpoof 一处 DobbyHook，x86 上跳过该属性伪装 hook，见该文件）。
ifeq ($(filter $(TARGET_ARCH_ABI),armeabi-v7a arm64-v8a),$(TARGET_ARCH_ABI))
include $(CLEAR_VARS)
LOCAL_MODULE := libdobby
LOCAL_SRC_FILES := Dobby/$(TARGET_ARCH_ABI)/libdobby.a
include $(PREBUILT_STATIC_LIBRARY)
endif

include $(CLEAR_VARS)
LOCAL_MODULE := xdl
LOCAL_CXXFLAGS := -std=c++11 -fno-exceptions -fno-rtti
LOCAL_EXPORT_C_INCLUDES:=$(LOCAL_PATH)
LOCAL_SRC_FILES := xdl/xdl.c \
    xdl/xdl_iterate.c \
    xdl/xdl_linker.c \
    xdl/xdl_lzma.c \
    xdl/xdl_util.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)
include $(BUILD_STATIC_LIBRARY)


include $(CLEAR_VARS)
# Collect all source files in the current directory
SRC1 := $(wildcard $(LOCAL_PATH)/*.cpp) $(wildcard $(LOCAL_PATH)/*.c)
# Collect all source files in Utils/
SRC2 := $(wildcard $(LOCAL_PATH)/Utils/*.cpp) $(wildcard $(LOCAL_PATH)/Utils/*.c)
# Collect all source files in Hook/
SRC3 := $(wildcard $(LOCAL_PATH)/Hook/*.cpp) $(wildcard $(LOCAL_PATH)/Hook/*.c)
# Collect all source files in JniHook/
SRC4 := $(wildcard $(LOCAL_PATH)/JniHook/*.cpp) $(wildcard $(LOCAL_PATH)/JniHook/*.c)

LOCAL_MODULE := blackbox
LOCAL_SRC_FILES := BoxCore.cpp \
hidden_api.cpp \
IO.cpp \
Utils/elf_util.cpp \
Hook/DexFileHook.cpp \
Hook/FileSystemHook.cpp \
Utils/VirtualSpoof.cpp \
Utils/HexDump.cpp \
Utils/AntiDetection.cpp \
Hook/VMClassLoaderHook.cpp \
Hook/UnixFileSystemHook.cpp \
Hook/BinderHook.cpp \
Hook/BaseHook.cpp \
JniHook/JniHook.cpp

LOCAL_C_INCLUDES += $(LOCAL_PATH)
LOCAL_CFLAGS += -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w -std=c++17
LOCAL_CPPFLAGS += -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w -Werror -fms-extensions
LOCAL_LDFLAGS += -Wl,--gc-sections,--strip-all,-z,max-page-size=16384
ifeq ($(filter $(TARGET_ARCH_ABI),armeabi-v7a arm64-v8a),$(TARGET_ARCH_ABI))
LOCAL_ARM_MODE := arm
endif

LOCAL_CPP_FEATURES := exceptions
ifeq ($(filter $(TARGET_ARCH_ABI),armeabi-v7a arm64-v8a),$(TARGET_ARCH_ABI))
LOCAL_STATIC_LIBRARIES := libdobby xdl
else
LOCAL_STATIC_LIBRARIES := xdl
endif
LOCAL_LDLIBS := -llog -landroid -lz
include $(BUILD_SHARED_LIBRARY)
