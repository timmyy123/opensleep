// Lets LiteRT-LM and llama.cpp open a model that lives inside another app (LLM Hub) without copying it.
//
// Both take a file path only, and Android gives an app no path into another app's storage: it gives a file descriptor,
// which cannot be reopened through /proc/self/fd (SELinux). So a shared model gets a made-up path under PREFIX, and this
// library, loaded before the engines, answers the few libc calls they open files with. For a PREFIX path it asks
// SharedModelFiles.openFd for a new read-only descriptor from LLM Hub, one per open, so every reader has its own
// position. Every other path goes straight to libc.
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define TAG "SharedModelFiles"
#define EXPORT __attribute__((visibility("default")))

static const char PREFIX[] = "/llmhub-shared/";

typedef int (*open_fn)(const char *, int, ...);
typedef int (*openat_fn)(int, const char *, int, ...);
typedef FILE *(*fopen_fn)(const char *, const char *);
typedef int (*stat_fn)(const char *, struct stat *);
typedef int (*access_fn)(const char *, int);

static open_fn real_open;
static openat_fn real_openat;
static fopen_fn real_fopen;
static stat_fn real_stat;
static stat_fn real_lstat;
static access_fn real_access;
static pthread_once_t once = PTHREAD_ONCE_INIT;

static JavaVM *vm;
static jobject files;
static jmethodID open_method;

// Looked up in libc itself: a plain call would come back to the functions below.
static void resolve(void) {
    void *libc = dlopen("libc.so", RTLD_NOW);
    if (libc == NULL) {
        __android_log_assert(NULL, TAG, "libc.so not found: %s", dlerror());
    }
    real_open = (open_fn) dlsym(libc, "open");
    real_openat = (openat_fn) dlsym(libc, "openat");
    real_fopen = (fopen_fn) dlsym(libc, "fopen");
    real_stat = (stat_fn) dlsym(libc, "stat");
    real_lstat = (stat_fn) dlsym(libc, "lstat");
    real_access = (access_fn) dlsym(libc, "access");
}

static int is_shared(const char *path) {
    return path != NULL && strncmp(path, PREFIX, sizeof(PREFIX) - 1) == 0;
}

// A new read-only descriptor for a shared model, or -1 with errno set.
static int shared_fd(const char *path) {
    if (vm == NULL || files == NULL) {
        errno = ENOENT;
        return -1;
    }
    JNIEnv *env = NULL;
    int attached = 0;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        // An engine's own worker thread.
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) {
            errno = EIO;
            return -1;
        }
        attached = 1;
    }
    int fd = -1;
    if (!(*env)->ExceptionCheck(env)) {
        jstring name = (*env)->NewStringUTF(env, path);
        if (name != NULL) {
            fd = (*env)->CallIntMethod(env, files, open_method, name);
            (*env)->DeleteLocalRef(env, name);
        }
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            fd = -1;
        }
    }
    if (attached) {
        (*vm)->DetachCurrentThread(vm);
    }
    if (fd < 0) {
        errno = ENOENT;
    }
    return fd;
}

// open() of a shared model: read-only, with the caller's O_DIRECT (llama.cpp's streaming reads) applied.
static int open_shared(const char *path, int flags) {
    if ((flags & O_ACCMODE) != O_RDONLY || (flags & (O_CREAT | O_TRUNC)) != 0) {
        errno = EROFS;
        return -1;
    }
    int fd = shared_fd(path);
    if (fd >= 0 && (flags & O_DIRECT) != 0) {
        int current = fcntl(fd, F_GETFL);
        if (current < 0 || fcntl(fd, F_SETFL, current | O_DIRECT) != 0) {
            int error = errno;
            close(fd);
            errno = error;
            return -1;
        }
    }
    return fd;
}

static int stat_shared(const char *path, struct stat *out) {
    int fd = shared_fd(path);
    if (fd < 0) {
        return -1;
    }
    int result = fstat(fd, out);
    int error = errno;
    close(fd);
    errno = error;
    return result;
}

EXPORT int open(const char *path, int flags, ...) {
    pthread_once(&once, resolve);
    if (is_shared(path)) {
        return open_shared(path, flags);
    }
    mode_t mode = 0;
    if ((flags & (O_CREAT | O_TMPFILE)) != 0) {
        va_list args;
        va_start(args, flags);
        mode = (mode_t) va_arg(args, int);
        va_end(args);
    }
    return real_open(path, flags, mode);
}

EXPORT int openat(int directory, const char *path, int flags, ...) {
    pthread_once(&once, resolve);
    if (is_shared(path)) {
        return open_shared(path, flags);
    }
    mode_t mode = 0;
    if ((flags & (O_CREAT | O_TMPFILE)) != 0) {
        va_list args;
        va_start(args, flags);
        mode = (mode_t) va_arg(args, int);
        va_end(args);
    }
    return real_openat(directory, path, flags, mode);
}

// What open(path, flags) compiles to with _FORTIFY_SOURCE.
EXPORT int __open_2(const char *path, int flags) {
    return open(path, flags);
}

EXPORT int __openat_2(int directory, const char *path, int flags) {
    return openat(directory, path, flags);
}

EXPORT FILE *fopen(const char *path, const char *mode) {
    pthread_once(&once, resolve);
    if (!is_shared(path)) {
        return real_fopen(path, mode);
    }
    if (mode == NULL || mode[0] != 'r' || strchr(mode, '+') != NULL) {
        errno = EROFS;
        return NULL;
    }
    int fd = shared_fd(path);
    if (fd < 0) {
        return NULL;
    }
    FILE *file = fdopen(fd, mode);
    if (file == NULL) {
        int error = errno;
        close(fd);
        errno = error;
    }
    return file;
}

EXPORT int stat(const char *path, struct stat *out) {
    pthread_once(&once, resolve);
    return is_shared(path) ? stat_shared(path, out) : real_stat(path, out);
}

EXPORT int lstat(const char *path, struct stat *out) {
    pthread_once(&once, resolve);
    return is_shared(path) ? stat_shared(path, out) : real_lstat(path, out);
}

EXPORT int access(const char *path, int mode) {
    pthread_once(&once, resolve);
    if (!is_shared(path)) {
        return real_access(path, mode);
    }
    if ((mode & (W_OK | X_OK)) != 0) {
        errno = EACCES;
        return -1;
    }
    int fd = shared_fd(path);
    if (fd < 0) {
        return -1;
    }
    close(fd);
    return 0;
}

// Tells the functions above which object opens shared models. Called once, right after the library is loaded.
EXPORT JNIEXPORT void JNICALL
Java_app_opensleep_domain_SharedModelFiles_nativeInstall(JNIEnv *env, jobject self) {
    if (files != NULL) {
        return;
    }
    jclass type = (*env)->GetObjectClass(env, self);
    open_method = (*env)->GetMethodID(env, type, "openFd", "(Ljava/lang/String;)I");
    if (open_method == NULL) {
        return; // NoSuchMethodError is pending
    }
    files = (*env)->NewGlobalRef(env, self);
    (*env)->GetJavaVM(env, &vm);
}
