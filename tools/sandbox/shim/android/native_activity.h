#include <jni.h>
#include "../shim_all.h"
struct ANativeActivity;
typedef struct ANativeActivityCallbacks {
    void (*onStart)(struct ANativeActivity *);
    void (*onResume)(struct ANativeActivity *);
    void *(*onSaveInstanceState)(struct ANativeActivity *, size_t *);
    void (*onPause)(struct ANativeActivity *);
    void (*onStop)(struct ANativeActivity *);
    void (*onDestroy)(struct ANativeActivity *);
    void (*onWindowFocusChanged)(struct ANativeActivity *, int);
    void (*onNativeWindowCreated)(struct ANativeActivity *, ANativeWindow *);
    void (*onNativeWindowResized)(struct ANativeActivity *, ANativeWindow *);
    void (*onNativeWindowRedrawNeeded)(struct ANativeActivity *, ANativeWindow *);
    void (*onNativeWindowDestroyed)(struct ANativeActivity *, ANativeWindow *);
    void (*onInputQueueCreated)(struct ANativeActivity *, AInputQueue *);
    void (*onInputQueueDestroyed)(struct ANativeActivity *, AInputQueue *);
    void (*onContentRectChanged)(struct ANativeActivity *, const ARect *);
    void (*onConfigurationChanged)(struct ANativeActivity *);
    void (*onLowMemory)(struct ANativeActivity *);
} ANativeActivityCallbacks;
typedef struct ANativeActivity {
    ANativeActivityCallbacks *callbacks;
    JavaVM *vm;
    JNIEnv *env;
    jobject clazz;
    const char *internalDataPath;
    const char *externalDataPath;
    int32_t sdkVersion;
    void *instance;
    AAssetManager *assetManager;
    const char *obbPath;
} ANativeActivity;

void ANativeActivity_setWindowFormat(ANativeActivity *a, int32_t format);
void ANativeActivity_setWindowFlags(ANativeActivity *a, uint32_t add, uint32_t remove);
