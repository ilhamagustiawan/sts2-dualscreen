// aot — lets Mono find the AOT images `make aot` pushes (docs/NATIVE.md).
//
// Mono looks for an assembly's AOT image at "<image name>.so". The engine
// opens assemblies from memory under their bare file name, so Mono asks the
// linker for "sts2.dll.so", which it searches for in the APK's native library
// directory, not where the image is. Mono then asks its dl fallbacks; this
// registers one that maps "<name>.dll.so" to the publish dir:
//
//   Mono: mono_dl_open("sts2.dll.so")  -> dlopen fails
//         fallback("sts2.dll.so")      -> dlopen("<publish>/sts2.dll.so")
//
// Any other name, or a missing image, returns NULL: Mono goes on as before.

#include <dlfcn.h>
#include <jni.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

#define TAG "STS2DualScreen"
#include "ds_log.h"

// mono/utils/mono-dl-fallback.h
typedef void *(*mono_dl_load)(const char *name, int flags, char **err, void *user_data);
typedef void *(*mono_dl_symbol)(void *handle, const char *name, char **err, void *user_data);
typedef void *(*mono_dl_close)(void *handle, void *user_data);
typedef void *(*mono_dl_fallback_register_fn)(mono_dl_load, mono_dl_symbol, mono_dl_close, void *);

#define MONO_LIB "libmonosgen-2.0.so"
#define IMAGE_SUFFIX ".dll.so"

static char g_dir[PATH_MAX];

static int is_image_name(const char *name) {
    size_t len = strlen(name), suffix = strlen(IMAGE_SUFFIX);
    return len > suffix && strcmp(name + len - suffix, IMAGE_SUFFIX) == 0;
}

// err is freed by Mono with its own allocator, so it stays NULL.
static void *load_image(const char *name, int flags, char **err, void *user_data) {
    (void)err; (void)user_data;
    if (name == NULL || !is_image_name(name)) {
        return NULL;
    }

    // "sts2.dll.so" or a path ending in it: the image of that name, here.
    const char *base = strrchr(name, '/');
    base = base ? base + 1 : name;
    char path[PATH_MAX];
    if (snprintf(path, sizeof path, "%s/%s", g_dir, base) >= (int)sizeof path) {
        return NULL;
    }
    if (access(path, F_OK) != 0) {
        return NULL;
    }

    void *handle = dlopen(path, flags ? flags : RTLD_LAZY);
    if (handle == NULL) {
        LOGW("AOT image %s not mapped: %s", base, dlerror());
        return NULL;
    }
    LOGD("AOT image %s mapped", base);
    return handle;
}

static void *find_symbol(void *handle, const char *name, char **err, void *user_data) {
    (void)err; (void)user_data;
    return dlsym(handle, name);
}

static void *close_image(void *handle, void *user_data) {
    (void)user_data;
    dlclose(handle);
    return NULL;
}

// Before the engine starts Mono. dlopen by name gives the copy the engine
// opens later; registering touches no runtime state, so it may come first.
JNIEXPORT jboolean JNICALL
Java_dev_sts2ds_launcher_AotImages_nativeInstall(JNIEnv *env, jclass cls, jstring dir) {
    (void)cls;
    const char *chars = (*env)->GetStringUTFChars(env, dir, NULL);
    if (chars == NULL) {
        return JNI_FALSE;
    }
    snprintf(g_dir, sizeof g_dir, "%s", chars);
    (*env)->ReleaseStringUTFChars(env, dir, chars);

    void *mono = dlopen(MONO_LIB, RTLD_NOW);
    mono_dl_fallback_register_fn reg = mono ? (mono_dl_fallback_register_fn)dlsym(mono, "mono_dl_fallback_register") : NULL;
    if (reg == NULL) {
        LOGW("AOT images off: %s", dlerror());
        return JNI_FALSE;
    }
    return reg(load_image, find_symbol, close_image, NULL) ? JNI_TRUE : JNI_FALSE;
}
