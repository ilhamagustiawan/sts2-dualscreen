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
//
// MonoMod on Android writes Harmony's detours straight into a method's code,
// as Mono's JIT code is writable. An image's code is read-only file text, so
// the write faults; each image's code is made writable once it is mapped.
// Mono opens the images of assemblies loaded by path (CoreLib, the compat
// pack) itself, without the fallback, so the dual-screen layer also calls
// ds_aot_unlock before Harmony patches anything.

#include <dlfcn.h>
#include <link.h>
#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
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

#define MAX_IMAGES 512

static char g_dir[PATH_MAX];
static char g_real_dir[PATH_MAX];

// Load addresses of images already unlocked: a second mprotect would need
// SELinux's execmod once a page has been written.
static ElfW(Addr) g_unlocked[MAX_IMAGES];
static int g_unlocked_count;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

static int is_image_name(const char *name) {
    size_t len = strlen(name), suffix = strlen(IMAGE_SUFFIX);
    return len > suffix && strcmp(name + len - suffix, IMAGE_SUFFIX) == 0;
}

static int is_unlocked(ElfW(Addr) base) {
    for (int i = 0; i < g_unlocked_count; i++) {
        if (g_unlocked[i] == base) {
            return 1;
        }
    }
    return 0;
}

// Makes the code segments of one mapped library writable, still executable.
static void unlock_code(const struct dl_phdr_info *info) {
    uintptr_t page = (uintptr_t)getpagesize();
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *ph = &info->dlpi_phdr[i];
        if (ph->p_type != PT_LOAD || !(ph->p_flags & PF_X)) {
            continue;
        }
        uintptr_t start = (info->dlpi_addr + ph->p_vaddr) & ~(page - 1);
        uintptr_t end = (info->dlpi_addr + ph->p_vaddr + ph->p_memsz + page - 1) & ~(page - 1);
        if (mprotect((void *)start, end - start, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
            LOGW("AOT image %s code stays read-only; Harmony patches on it will crash", info->dlpi_name);
        }
    }
}

// dl_iterate_phdr callback: unlocks each image in the publish dir not yet
// unlocked. The linker keeps real paths: "/data/data/<pkg>/...", where
// filesDir says "/data/user/0/<pkg>/...".
static int unlock_image(struct dl_phdr_info *info, size_t size, void *data) {
    (void)size; (void)data;
    const char *name = info->dlpi_name;
    size_t dir = strlen(g_real_dir);
    if (name == NULL || strncmp(name, g_real_dir, dir) != 0 || name[dir] != '/' || !is_image_name(name)) {
        return 0;
    }
    if (is_unlocked(info->dlpi_addr) || g_unlocked_count == MAX_IMAGES) {
        return 0;
    }
    g_unlocked[g_unlocked_count++] = info->dlpi_addr;
    unlock_code(info);
    return 0;
}

// From Mono's image loads on any thread and from the game thread.
__attribute__((visibility("default"))) void ds_aot_unlock(void) {
    if (g_real_dir[0] == '\0') {
        return;
    }
    pthread_mutex_lock(&g_lock);
    dl_iterate_phdr(unlock_image, NULL);
    pthread_mutex_unlock(&g_lock);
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
    ds_aot_unlock();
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
    if (realpath(g_dir, g_real_dir) == NULL) {
        g_real_dir[0] = '\0';
    }
    (*env)->ReleaseStringUTFChars(env, dir, chars);

    void *mono = dlopen(MONO_LIB, RTLD_NOW);
    mono_dl_fallback_register_fn reg = mono ? (mono_dl_fallback_register_fn)dlsym(mono, "mono_dl_fallback_register") : NULL;
    if (reg == NULL) {
        LOGW("AOT images off: %s", dlerror());
        return JNI_FALSE;
    }
    return reg(load_image, find_symbol, close_image, NULL) ? JNI_TRUE : JNI_FALSE;
}
