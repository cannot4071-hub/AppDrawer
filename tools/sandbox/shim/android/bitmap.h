#include <jni.h>
#include "../shim_all.h"
typedef struct { uint32_t width, height, stride; int32_t format; uint32_t flags; } AndroidBitmapInfo;
#define ANDROID_BITMAP_RESULT_SUCCESS 0
int AndroidBitmap_getInfo(JNIEnv *, jobject, AndroidBitmapInfo *);
int AndroidBitmap_lockPixels(JNIEnv *, jobject, void **);
int AndroidBitmap_unlockPixels(JNIEnv *, jobject);
