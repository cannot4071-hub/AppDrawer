/* Minimal stand-ins for bionic / NDK headers, used ONLY by the sandbox build
 * (zig freestanding + stub .so files). The real NDK build does not use these.
 * Declarations match the Android NDK ABI for arm64-v8a / x86_64. */
#ifndef SHIM_ALL_H
#define SHIM_ALL_H
#include <stddef.h>
#include <stdint.h>
#include <stdarg.h>

/* libc */
void *malloc(size_t); void *calloc(size_t, size_t); void *realloc(void *, size_t); void free(void *);
void qsort(void *, size_t, size_t, int (*)(const void *, const void *));
void *memcpy(void *, const void *, size_t); void *memset(void *, int, size_t);
int memcmp(const void *, const void *, size_t);
size_t strlen(const char *); int strcmp(const char *, const char *);
char *strchr(const char *, int);
int strcasecmp(const char *, const char *); char *strdup(const char *);
int usleep(unsigned int);
typedef long pthread_t;
int pthread_create(pthread_t *, const void *, void *(*)(void *), void *);
int pthread_join(pthread_t, void **);
struct timespec { long tv_sec; long tv_nsec; };
#define CLOCK_MONOTONIC 1
int clock_gettime(int, struct timespec *);
float expf(float); float sqrtf(float);

/* libdl */
#ifdef __LP64__
#define RTLD_NOW 2
#else
#define RTLD_NOW 0
#endif
void *dlopen(const char *, int); void *dlsym(void *, const char *);

/* liblog */
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_ERROR 6
int __android_log_print(int, const char *, const char *, ...);

/* libandroid */
typedef struct ANativeWindow ANativeWindow;
typedef struct AInputQueue AInputQueue;
typedef struct AInputEvent AInputEvent;
typedef struct ALooper ALooper;
typedef struct AAssetManager AAssetManager;
typedef struct { int32_t left, top, right, bottom; } ARect;
typedef struct ANativeWindow_Buffer {
    int32_t width, height, stride, format; void *bits; uint32_t reserved[6];
} ANativeWindow_Buffer;
#define WINDOW_FORMAT_RGBA_8888 1
int32_t ANativeWindow_setBuffersGeometry(ANativeWindow *, int32_t, int32_t, int32_t);
int32_t ANativeWindow_lock(ANativeWindow *, ANativeWindow_Buffer *, ARect *);
int32_t ANativeWindow_unlockAndPost(ANativeWindow *);
int32_t ANativeWindow_getWidth(ANativeWindow *);
int32_t ANativeWindow_getHeight(ANativeWindow *);

#define ALOOPER_PREPARE_ALLOW_NON_CALLBACKS 1
typedef int (*ALooper_callbackFunc)(int fd, int events, void *data);
ALooper *ALooper_prepare(int opts);
int ALooper_pollOnce(int timeoutMillis, int *outFd, int *outEvents, void **outData);
void ALooper_wake(ALooper *);

#define AINPUT_EVENT_TYPE_KEY 1
#define AINPUT_EVENT_TYPE_MOTION 2
#define AKEY_EVENT_ACTION_DOWN 0
#define AKEY_EVENT_ACTION_UP 1
#define AKEYCODE_BACK 4
#define AMOTION_EVENT_ACTION_MASK 0xff
#define AMOTION_EVENT_ACTION_DOWN 0
#define AMOTION_EVENT_ACTION_UP 1
#define AMOTION_EVENT_ACTION_MOVE 2
#define AMOTION_EVENT_ACTION_CANCEL 3
#define AMOTION_EVENT_ACTION_SCROLL 8
#define AMOTION_EVENT_AXIS_VSCROLL 9
int32_t AInputQueue_getEvent(AInputQueue *, AInputEvent **);
int32_t AInputQueue_preDispatchEvent(AInputQueue *, AInputEvent *);
void AInputQueue_finishEvent(AInputQueue *, AInputEvent *, int);
void AInputQueue_attachLooper(AInputQueue *, ALooper *, int, ALooper_callbackFunc, void *);
void AInputQueue_detachLooper(AInputQueue *);
int32_t AInputEvent_getType(const AInputEvent *);
int32_t AKeyEvent_getKeyCode(const AInputEvent *);
int32_t AKeyEvent_getAction(const AInputEvent *);
int32_t AMotionEvent_getAction(const AInputEvent *);
int64_t AMotionEvent_getEventTime(const AInputEvent *);
float AMotionEvent_getX(const AInputEvent *, size_t);
float AMotionEvent_getY(const AInputEvent *, size_t);
float AMotionEvent_getAxisValue(const AInputEvent *, int32_t, size_t);

/* libjnigraphics (needs jni.h first) */
#endif

/* multi-touch, same values as the NDK */
#define AMOTION_EVENT_ACTION_POINTER_UP 6
#define AMOTION_EVENT_ACTION_POINTER_INDEX_MASK 0xff00
#define AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT 8

