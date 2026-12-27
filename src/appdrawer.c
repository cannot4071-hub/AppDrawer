/*
 * App Drawer - a tiny Android home screen that is only an app grid.
 * Pure C: NativeActivity + JNI calls into the framework, software rendering.
 *
 *   tap         open app
 *   long press  open the system "App info" page (uninstall, etc.)
 *   back        jump to the top
 *
 * The strips along the left and right edges never open anything: they are for scrolling.
 * Their width is set in Dock Settings; switched off, the layout is the plain old one.
 * Runs on Android 5.0+; anything newer is checked against sdk() before use.
 */
#include <jni.h>
#include <android/native_activity.h>
#include <android/native_window.h>
#include <android/looper.h>
#include <android/input.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>
#include <math.h>
#include <dlfcn.h>
#if defined(__ARM_NEON) && !defined(NO_NEON)
#include <arm_neon.h>
#endif

#define EDGE_DP 32            /* default width of each scroll strip */
#define EDGE_OFF_PX 20        /* the dead strip used when the setting is off */
#define KEEP_ROWS 4           /* rows rendered ahead of, and kept behind, the screen */
#define GC_EVERY 8            /* APKs opened between clean-ups */
#define KEEP_ROWS_UNLOAD 1    /* the same with "Unload off-screen icons": just enough to scroll into */
#define BAND_ROWS 48          /* rows converted at a time for 4, 8, 16 and 64-bit */
#define FMT_565 4
#define FMT_FP16 22
#define SELF_PKG "app.mrgemstar.appdrawer"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AppDrawer", __VA_ARGS__)

typedef struct {
    char *pkg, *cls, *label;
    jobject ri;               /* global ref to ResolveInfo */
    uint32_t *icon;           /* packed (pack.h): premultiplied RGBA, or 565 */
    uint32_t *text;           /* packed label coverage; it is always white */
    int tried;                /* the loader has taken it */
    char *src;                /* the APK's path: a new one means the app was updated */
} App;

/* ---------- state owned by the render thread ---------- */
static ANativeActivity *g_act;
static JNIEnv *E;
static ALooper *g_lp;
static ANativeWindow *g_win;
static AInputQueue *g_q;
static int g_resumed, g_quit, g_dirty, g_check = 1;
static int g_scroll_dir = 1;                   /* last way the list moved */
static int g_unload = 1;                       /* from Dock Settings */
/* Keep icons while away and redraw less ("Unload unfocused icons" switched off). Written by the render thread under
 * s_apps_lock; a_saver is the copy for the UI thread. */
static int g_saver;
static atomic_int a_saver;
static int g_tbits = 32, g_tgray;              /* the tone 16-bit icons were made with */
static char *g_look;                           /* language and dark mode the icons were made in */
static int g_relabel;                          /* the language changed: read the names again */
static int g_secret;                           /* this is Secret.java's grid, not the home screen */
static atomic_int a_secret;                    /* the same, for the UI thread */
static int g_keep = KEEP_ROWS_UNLOAD;          /* guarded by s_apps_lock */
static int g_fps;                              /* chosen home screen rate */
static double g_period, g_next;                /* 0: every vsync; else when to draw next */
static int32_t (*g_set_rate)(ANativeWindow *, float, int8_t);
static int g_edge;                             /* width of each side strip, pixels */
static int g_rev;                              /* icon style revision */
static int g_wall;                             /* show the system wallpaper; off by default */
static int g_bits = 32, g_gray;                /* "Color options" */
static int g_small = -1;   /* icons held as 16-bit, for a 16-bit screen; -1: not decided */
static jclass g_fpscls; static jfieldID g_fpsid; static jint g_frames;
static int g_no64;                             /* this phone refused a 64-bit buffer */
static uint32_t *g_band;                       /* 32-bit rows waiting to be converted */
static int g_band_w;
#include "color.h"
#include "pack.h"
#include "lz4.h"
static int g_lz4;                              /* "LZ4 compression"; guarded by s_apps_lock */
static uint32_t *g_scratch;                    /* render thread: the picture being drawn */
static size_t g_scratch_size;
static int g_edge_on = 1, g_edge_px = -1;      /* from Dock Settings; -1: EDGE_DP */
static atomic_int a_labelw;                    /* widest a label may be, pixels */

/* A-Z bar: a few integers and a constant font, so it never allocates, on or off */
#define AZ_DP 24              /* width of the letter bar */
#define AZ_GAP_PX 10          /* clear space between the bar and the icons */
#define AZ_DIM_S 0.7          /* how long the other apps stay dark */
static int g_az_h = -1;                        /* chosen bar height, pixels; -1: full */
static int g_az_on = 1, g_left;                /* g_left: where the grid starts */
static int g_azdrag, g_az_last = -1, g_dim = -1;   /* letters are 0..25, -1: none */
static double g_dim_until;
/* 5x7 capitals, one byte per row, in read-only memory */
static const uint8_t AZ_FONT[26][7] = {
    {14,17,17,31,17,17,17}, {30,17,17,30,17,17,30}, {14,17,16,16,16,17,14}, {30,17,17,17,17,17,30},
    {31,16,16,30,16,16,31}, {31,16,16,30,16,16,16}, {14,17,16,23,17,17,15}, {17,17,17,31,17,17,17},
    {14,4,4,4,4,4,14},      {7,2,2,2,2,18,12},      {17,18,20,24,20,18,17}, {16,16,16,16,16,16,31},
    {17,27,21,21,17,17,17}, {17,25,21,19,17,17,17}, {14,17,17,17,17,17,14}, {30,17,17,30,16,16,16},
    {14,17,17,17,21,18,13}, {30,17,17,30,20,18,17}, {15,16,16,14,1,1,30},   {31,4,4,4,4,4,4},
    {17,17,17,17,17,17,14}, {17,17,17,17,17,10,4},  {17,17,17,21,21,27,17}, {17,17,10,4,10,17,17},
    {17,17,10,4,4,4,4},     {31,1,2,4,8,16,31}};

static App *g_apps;
static int g_napps;
static uint64_t g_sig;

static float g_density = 2.75f, g_textscale = 2.75f;
static int g_icon, g_tw, g_th;                 /* icon size, label bitmap size */
static int g_W, g_H, g_cols = 4, g_cw, g_rowh, g_padtop, g_padbot;
static int g_top, g_bot;          /* pixels covered by status / navigation bars */

static float g_scroll, g_vel;
static int g_touching, g_dragging, g_longfired, g_caught, g_press = -1;
static float g_x0, g_y0, g_scroll0;
static double g_tdown, g_tanim, g_tdrag;
#define NSAMP 8
static struct { double t; float y; } g_samp[NSAMP];
static int g_nsamp;

/* Choreographer (Android 7+), looked up at run time so older versions still load us */
typedef struct AChoreographer AChoreographer;
static AChoreographer *g_chor;
static void (*g_post_frame)(AChoreographer *, void (*)(long, void *), void *);
static int g_frame_pending;

/* ---------- state shared with the icon loader ---------- */
static atomic_flag s_apps_lock = ATOMIC_FLAG_INIT;   /* g_apps, and the rows below */
static int g_first_row, g_end_row, g_row_cols = 4, g_row_dir = 1;
static uint32_t g_gen;                               /* bumped when g_apps is replaced */
static atomic_int a_loaded, a_stop;
static atomic_int a_styled;                          /* "Icon shapes and zoom" is on */
static _Atomic(ALooper *) a_loader;
static pthread_t g_loader;

/* ---------- state shared with the UI thread ---------- */
static atomic_flag s_lock = ATOMIC_FLAG_INIT;
static ANativeWindow *s_win;
static AInputQueue *s_q;
static int s_resumed, s_redraw, s_resume_evt, s_quit, s_lowmem, s_config, s_recheck;
static int s_ctop, s_cbot;         /* content rect from the system */
static _Atomic(ANativeWindow *) a_win;   /* what the render thread is using */
static _Atomic(AInputQueue *) a_q;
static _Atomic(ALooper *) a_looper;
static pthread_t g_thread;

static void lock(void)   { while (atomic_flag_test_and_set_explicit(&s_lock, memory_order_acquire)) usleep(50); }
static void unlock(void) { atomic_flag_clear_explicit(&s_lock, memory_order_release); }
static void apps_lock(void) {
    while (atomic_flag_test_and_set_explicit(&s_apps_lock, memory_order_acquire)) usleep(200);
}
static void apps_unlock(void) { atomic_flag_clear_explicit(&s_apps_lock, memory_order_release); }
static int sdk(void) { return g_act->sdkVersion; }

static double now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

/* ---------- JNI ---------- */
static struct {
    jmethodID getPM, getRes, startActivity;
    jclass IconStyle, Cache;
    jmethodID style, cacheLabel, cacheOpened, cacheEntry, cacheLook;
    jfieldID sourceDir;
    jclass Hidden;
    jmethodID hiddenRead, hiddenShown, pick;
    jclass Intent, Uri, TextUtils;
    jmethodID intentNew, addCategory, setClassName, addFlags, setData, uriParse;
    jmethodID queryActivities, listSize, listGet;
    jmethodID loadLabel, loadIcon, toString;
    jfieldID activityInfo, packageName, name;
    jmethodID erase, setBounds, draw, ellipsize, drawText;
    jmethodID getWindow, getDecor, getInsets, insetTop, insetBottom;
    jmethodID getResForApp, getIconRes, getDrawable, getBg, getFg;
    jfieldID appInfo;
    jclass Adaptive;
    jobject pm, iconBmp, iconCanvas, textBmp, textCanvas, paint, truncEnd;
} j;

#define OBJ(o, ...)  (*E)->CallObjectMethod(E, (o), __VA_ARGS__)
#define VOID(o, ...) (*E)->CallVoidMethod(E, (o), __VA_ARGS__)
#define STR(s)       (*E)->NewStringUTF(E, (s))

/* The macros above use whichever E is in scope: the loader thread passes its own. */
static int jex_in(JNIEnv *E) {
    if (!(*E)->ExceptionCheck(E)) return 0;
    (*E)->ExceptionDescribe(E);
    (*E)->ExceptionClear(E);
    return 1;
}
#define jex() jex_in(E)
static jclass cls(const char *n) { return (*E)->FindClass(E, n); }
static jclass gcls(const char *n) { return (*E)->NewGlobalRef(E, cls(n)); }
static jmethodID mid(jclass c, const char *n, const char *s) { return (*E)->GetMethodID(E, c, n, s); }
static jmethodID smid(jclass c, const char *n, const char *s) { return (*E)->GetStaticMethodID(E, c, n, s); }
static jobject global(jobject o) { return (*E)->NewGlobalRef(E, o); }
static jobject static_obj(const char *c, const char *field, const char *sig) {
    jclass k = cls(c);
    return (*E)->GetStaticObjectField(E, k, (*E)->GetStaticFieldID(E, k, field, sig));
}

static char *dup_jstr(jstring s) {
    if (!s) return strdup("");
    const char *u = (*E)->GetStringUTFChars(E, s, NULL);
    char *r = strdup(u ? u : "");
    if (u) (*E)->ReleaseStringUTFChars(E, s, u);
    return r;
}

static void init_jni(void) {
    jobject act = g_act->clazz;
    jclass Act = (*E)->GetObjectClass(E, act);
    j.getPM = mid(Act, "getPackageManager", "()Landroid/content/pm/PackageManager;");
    j.getRes = mid(Act, "getResources", "()Landroid/content/res/Resources;");
    j.startActivity = mid(Act, "startActivity", "(Landroid/content/Intent;)V");
    j.pm = global(OBJ(act, j.getPM));
    j.getWindow = mid(Act, "getWindow", "()Landroid/view/Window;");
    j.getDecor = mid(cls("android/view/Window"), "getDecorView", "()Landroid/view/View;");
    if (sdk() >= 23) {
        j.getInsets = mid(cls("android/view/View"), "getRootWindowInsets",
                          "()Landroid/view/WindowInsets;");
        jclass Insets = cls("android/view/WindowInsets");
        j.insetTop = mid(Insets, "getSystemWindowInsetTop", "()I");
        j.insetBottom = mid(Insets, "getSystemWindowInsetBottom", "()I");
    }
    j.getResForApp = mid(cls("android/content/pm/PackageManager"), "getResourcesForApplication",
                         "(Landroid/content/pm/ApplicationInfo;)Landroid/content/res/Resources;");
    j.getDrawable = mid(cls("android/content/res/Resources"), "getDrawable",
                        "(ILandroid/content/res/Resources$Theme;)Landroid/graphics/drawable/Drawable;");
    j.Adaptive = NULL;
    if (sdk() >= 26) {
        j.Adaptive = gcls("android/graphics/drawable/AdaptiveIconDrawable");
        j.getBg = mid(j.Adaptive, "getBackground", "()Landroid/graphics/drawable/Drawable;");
        j.getFg = mid(j.Adaptive, "getForeground", "()Landroid/graphics/drawable/Drawable;");
    }

    jobject res = OBJ(act, j.getRes);
    jobject dm = OBJ(res, mid(cls("android/content/res/Resources"), "getDisplayMetrics",
                              "()Landroid/util/DisplayMetrics;"));
    jclass DM = cls("android/util/DisplayMetrics");
    g_density = (*E)->GetFloatField(E, dm, (*E)->GetFieldID(E, DM, "density", "F"));
    g_textscale = (*E)->GetFloatField(E, dm, (*E)->GetFieldID(E, DM, "scaledDensity", "F"));
    if (g_density < 0.5f) g_density = 2.75f;
    if (g_textscale < 0.5f) g_textscale = g_density;
    if (g_textscale > g_density * 1.3f) g_textscale = g_density * 1.3f;
    g_icon = (int)(56 * g_density + 0.5f);
    g_tw = (int)(92 * g_density);
    g_th = (int)(22 * g_density);

    j.Intent = gcls("android/content/Intent");
    j.intentNew = mid(j.Intent, "<init>", "(Ljava/lang/String;)V");
    j.addCategory = mid(j.Intent, "addCategory", "(Ljava/lang/String;)Landroid/content/Intent;");
    j.setClassName = mid(j.Intent, "setClassName",
                         "(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;");
    j.addFlags = mid(j.Intent, "addFlags", "(I)Landroid/content/Intent;");
    j.setData = mid(j.Intent, "setData", "(Landroid/net/Uri;)Landroid/content/Intent;");
    j.Uri = gcls("android/net/Uri");
    j.uriParse = smid(j.Uri, "parse", "(Ljava/lang/String;)Landroid/net/Uri;");

    j.queryActivities = mid(cls("android/content/pm/PackageManager"), "queryIntentActivities",
                            "(Landroid/content/Intent;I)Ljava/util/List;");
    jclass List = cls("java/util/List");
    j.listSize = mid(List, "size", "()I");
    j.listGet = mid(List, "get", "(I)Ljava/lang/Object;");

    jclass RI = cls("android/content/pm/ResolveInfo");
    j.loadLabel = mid(RI, "loadLabel", "(Landroid/content/pm/PackageManager;)Ljava/lang/CharSequence;");
    j.loadIcon = mid(RI, "loadIcon",
                     "(Landroid/content/pm/PackageManager;)Landroid/graphics/drawable/Drawable;");
    j.activityInfo = (*E)->GetFieldID(E, RI, "activityInfo", "Landroid/content/pm/ActivityInfo;");
    jclass AI = cls("android/content/pm/ActivityInfo");
    j.packageName = (*E)->GetFieldID(E, AI, "packageName", "Ljava/lang/String;");
    j.name = (*E)->GetFieldID(E, AI, "name", "Ljava/lang/String;");
    j.getIconRes = mid(AI, "getIconResource", "()I");
    j.appInfo = (*E)->GetFieldID(E, AI, "applicationInfo", "Landroid/content/pm/ApplicationInfo;");
    j.sourceDir = (*E)->GetFieldID(E, cls("android/content/pm/ApplicationInfo"), "sourceDir",
                                   "Ljava/lang/String;");
    j.toString = mid(cls("java/lang/CharSequence"), "toString", "()Ljava/lang/String;");

    jclass Bitmap = cls("android/graphics/Bitmap");
    jobject argb = static_obj("android/graphics/Bitmap$Config", "ARGB_8888",
                              "Landroid/graphics/Bitmap$Config;");
    jmethodID create = smid(Bitmap, "createBitmap",
                            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    j.erase = mid(Bitmap, "eraseColor", "(I)V");
    j.iconBmp = global((*E)->CallStaticObjectMethod(E, Bitmap, create, g_icon, g_icon, argb));
    j.textBmp = global((*E)->CallStaticObjectMethod(E, Bitmap, create, g_tw, g_th, argb));

    jclass Canvas = cls("android/graphics/Canvas");
    jmethodID canvasNew = mid(Canvas, "<init>", "(Landroid/graphics/Bitmap;)V");
    j.iconCanvas = global((*E)->NewObject(E, Canvas, canvasNew, j.iconBmp));
    j.textCanvas = global((*E)->NewObject(E, Canvas, canvasNew, j.textBmp));
    j.drawText = mid(Canvas, "drawText", "(Ljava/lang/String;FFLandroid/graphics/Paint;)V");

    jclass Drawable = cls("android/graphics/drawable/Drawable");
    j.setBounds = mid(Drawable, "setBounds", "(IIII)V");
    j.draw = mid(Drawable, "draw", "(Landroid/graphics/Canvas;)V");

    /* our own class: only the activity's class loader can find it */
    jobject loader = OBJ(g_act->clazz, mid(cls("android/content/Context"), "getClassLoader",
                                           "()Ljava/lang/ClassLoader;"));
    jobject style = OBJ(loader, mid(cls("java/lang/ClassLoader"), "loadClass",
        "(Ljava/lang/String;)Ljava/lang/Class;"), STR("app.mrgemstar.appdrawer.IconStyle"));
    if (!jex() && style) {
        j.IconStyle = global(style);
        j.style = smid(j.IconStyle, "style", "(Landroid/content/Context;"
                       "Landroid/content/pm/ResolveInfo;Landroid/graphics/Bitmap;)V");
    }

    jobject fps = OBJ(loader, mid(cls("java/lang/ClassLoader"), "loadClass",
        "(Ljava/lang/String;)Ljava/lang/Class;"), STR("app.mrgemstar.appdrawer.Fps"));
    if (!jex() && fps) {
        g_fpscls = global(fps);
        g_fpsid = (*E)->GetStaticFieldID(E, g_fpscls, "frames", "I");
        jex();
    }

    jobject hidden = OBJ(loader, mid(cls("java/lang/ClassLoader"), "loadClass",
        "(Ljava/lang/String;)Ljava/lang/Class;"), STR("app.mrgemstar.appdrawer.Hidden"));
    if (!jex() && hidden) {
        j.Hidden = global(hidden);
        j.hiddenRead = smid(j.Hidden, "read", "(Landroid/content/Context;)V");
        j.hiddenShown = smid(j.Hidden, "shown", "(Ljava/lang/String;Z)Z");
    }
    jobject secret = OBJ(loader, mid(cls("java/lang/ClassLoader"), "loadClass",
        "(Ljava/lang/String;)Ljava/lang/Class;"), STR("app.mrgemstar.appdrawer.Secret"));
    g_secret = !jex() && secret && (*E)->IsInstanceOf(E, act, secret);
    atomic_store(&a_secret, g_secret);
    if (g_secret) j.pick = mid(secret, "pick", "()V");

    jobject cache = OBJ(loader, mid(cls("java/lang/ClassLoader"), "loadClass",
        "(Ljava/lang/String;)Ljava/lang/Class;"), STR("app.mrgemstar.appdrawer.IconCache"));
    if (!jex() && cache) {
        j.Cache = global(cache);
        j.cacheLabel = smid(j.Cache, "label", "(Landroid/content/Context;"
                            "Landroid/content/pm/ResolveInfo;)Ljava/lang/String;");
        j.cacheOpened = smid(j.Cache, "opened", "()Z");
        j.cacheLook = smid(j.Cache, "look", "(Landroid/content/Context;)Ljava/lang/String;");
        j.cacheEntry = smid(j.Cache, "entry", "(Landroid/content/Context;"
                            "Landroid/content/pm/ResolveInfo;I)Ljava/lang/String;");
    }

    jclass TextPaint = cls("android/text/TextPaint");
    j.paint = global((*E)->NewObject(E, TextPaint, mid(TextPaint, "<init>", "(I)V"), 1 /* ANTI_ALIAS */));
    VOID(j.paint, mid(TextPaint, "setColor", "(I)V"), (jint)-1);
    VOID(j.paint, mid(TextPaint, "setTextSize", "(F)V"), (double)(12.0f * g_textscale));
    VOID(j.paint, mid(TextPaint, "setTextAlign", "(Landroid/graphics/Paint$Align;)V"),
         static_obj("android/graphics/Paint$Align", "CENTER", "Landroid/graphics/Paint$Align;"));
    j.TextUtils = gcls("android/text/TextUtils");
    j.ellipsize = smid(j.TextUtils, "ellipsize",
        "(Ljava/lang/CharSequence;Landroid/text/TextPaint;FLandroid/text/TextUtils$TruncateAt;)"
        "Ljava/lang/CharSequence;");
    j.truncEnd = global(static_obj("android/text/TextUtils$TruncateAt", "END",
                                   "Landroid/text/TextUtils$TruncateAt;"));
    jex();
}

/* ---------- app list ---------- */
static void free_apps(App *a, int n) {
    for (int i = 0; i < n; i++) {
        free(a[i].pkg); free(a[i].cls); free(a[i].label); free(a[i].src);
        free(a[i].icon); free(a[i].text);
        if (a[i].ri) (*E)->DeleteGlobalRef(E, a[i].ri);
    }
    free(a);
}

static int by_label(const void *x, const void *y) {
    const App *a = x, *b = y;
    int r = strcasecmp(a->label, b->label);
    if (!r) r = strcmp(a->pkg, b->pkg);
    if (!r) r = strcmp(a->cls, b->cls);
    return r;
}

/* Returns NULL only if the query itself failed. */
static App *query_apps(int *out_n) {
    *out_n = 0;
    if ((*E)->PushLocalFrame(E, 32)) { jex(); return NULL; }
    jobject intent = (*E)->NewObject(E, j.Intent, j.intentNew, STR("android.intent.action.MAIN"));
    OBJ(intent, j.addCategory, STR("android.intent.category.LAUNCHER"));
    jobject list = OBJ(j.pm, j.queryActivities, intent, (jint)0);
    if (jex() || !list) { (*E)->PopLocalFrame(E, NULL); return NULL; }

    int total = (*E)->CallIntMethod(E, list, j.listSize);
    App *a = calloc((total > 0 ? total : 0) + 1, sizeof(App));   /* one spare: the + tile */
    if (j.Hidden) {
        (*E)->CallStaticVoidMethod(E, j.Hidden, j.hiddenRead, g_act->clazz);
        jex();
    }
    int n = 0;
    for (int i = 0; a && i < total; i++) {
        if ((*E)->PushLocalFrame(E, 32)) { jex(); break; }
        jobject ri = OBJ(list, j.listGet, (jint)i);
        jobject ai = ri ? (*E)->GetObjectField(E, ri, j.activityInfo) : NULL;
        if (ai) {
            char *pkg = dup_jstr((*E)->GetObjectField(E, ai, j.packageName));
            char *name = dup_jstr((*E)->GetObjectField(E, ai, j.name));
            int self = !strcmp(pkg, SELF_PKG) && !strcmp(name, "android.app.NativeActivity");
            if (!self && j.Hidden) {       /* each grid has its own half of the apps */
                self = !(*E)->CallStaticBooleanMethod(E, j.Hidden, j.hiddenShown,
                        (*E)->GetObjectField(E, ai, j.packageName), (jboolean)g_secret);
                jex();
                if (g_secret && !strcmp(pkg, SELF_PKG)) self = 1;
            }
            if (!self) {   /* hide the drawer itself, keep the Smart Dock icon */
                jobject info = (*E)->GetObjectField(E, ai, j.appInfo);
                char *src = dup_jstr(info ? (*E)->GetObjectField(E, info, j.sourceDir) : NULL);
                const char *known = NULL;
                for (int k = 0; g_saver && !g_relabel && src && k < g_napps; k++)
                    if (!strcmp(pkg, g_apps[k].pkg) && !strcmp(name, g_apps[k].cls)
                            && g_apps[k].src && !strcmp(src, g_apps[k].src)) {
                        known = g_apps[k].label;
                        break;
                    }
                jstring labs = NULL;
                if (known) {
                } else if (j.Cache) {
                    labs = (*E)->CallStaticObjectMethod(E, j.Cache, j.cacheLabel, g_act->clazz, ri);
                    if (jex()) labs = NULL;
                } else {
                    jobject lab = OBJ(ri, j.loadLabel, j.pm);
                    if (!jex() && lab) labs = OBJ(lab, j.toString);
                }
                a[n].pkg = pkg;
                a[n].cls = strdup(name);
                a[n].label = known ? strdup(known) : dup_jstr(labs);
                a[n].src = src;
                a[n].ri = global(ri);
                n++;
            } else {
                free(pkg);
            }
            free(name);
        }
        jex();
        (*E)->PopLocalFrame(E, NULL);
    }
    (*E)->PopLocalFrame(E, NULL);
    if (a) qsort(a, n, sizeof(App), by_label);
    if (a && g_secret) {           /* the space keeps it out of the letter bar */
        a[n].pkg = strdup("+");
        a[n].cls = strdup("");
        a[n].label = strdup(" Add");
        n++;
    }
    *out_n = n;
    return a;
}

static uint64_t hash_str(uint64_t h, const char *s) {
    for (; *s; s++) h = (h ^ (unsigned char)*s) * 1099511628211ULL;
    return (h ^ 0xff) * 1099511628211ULL;
}

static uint32_t *pack_bitmap(JNIEnv *E, jobject bmp, int w, int h) {
    AndroidBitmapInfo info;
    void *src;
    if (AndroidBitmap_getInfo(E, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return NULL;
    if (AndroidBitmap_lockPixels(E, bmp, &src) != ANDROID_BITMAP_RESULT_SUCCESS) return NULL;
    uint32_t *out = pack(src, info.stride, w, h, 4);
    AndroidBitmap_unlockPixels(E, bmp);
    return out;
}

/* Labels are white, so one byte per pixel (alpha) is enough. */
static uint32_t *pack_alpha(JNIEnv *E, jobject bmp, int w, int h) {
    AndroidBitmapInfo info;
    void *src;
    if (AndroidBitmap_getInfo(E, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return NULL;
    uint8_t *a = malloc((size_t)w * h);
    if (!a) return NULL;
    if (AndroidBitmap_lockPixels(E, bmp, &src) != ANDROID_BITMAP_RESULT_SUCCESS) { free(a); return NULL; }
    for (int y = 0; y < h; y++) {
        const uint8_t *row = (const uint8_t *)src + (size_t)y * info.stride;
        for (int x = 0; x < w; x++) a[(size_t)y * w + x] = row[x * 4 + 3];
    }
    AndroidBitmap_unlockPixels(E, bmp);
    uint32_t *out = pack(a, (size_t)w, w, h, 1);
    free(a);
    return out;
}

/* ---------- saved icons, read and written here: no Java array or Bitmap in between ---------- */
/* The file starts with what it was made from; anything else is drawn again. */
static uint32_t *load_icon(const char *path, const char *head) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    size_t len = strlen(head) + 1, table = (size_t)(g_icon + 1) * 4;
    char *was = malloc(len);
    uint32_t *at = NULL;
    int ok = 0;
    if (was && fread(was, 1, len, f) == len && !memcmp(was, head, len)) {
        at = malloc(table);
        if (at && fread(at, 1, table, f) == table) {
            size_t size = at[g_icon];
            if (size >= table && size <= pack_most(g_icon, g_icon, 4)) {
                uint32_t *all = realloc(at, size);
                if (all) {
                    at = all;
                    ok = fread((uint8_t *)at + table, 1, size - table, f) == size - table
                         && pack_ok(at, size, g_icon, g_icon, 4);
                }
            }
        }
    }
    free(was);
    fclose(f);
    if (!ok) { free(at); return NULL; }
    return at;
}

/* Written beside and then renamed, so a cut-short file is never read. Only a cache. */
static void save_icon(const char *path, const char *head, const uint32_t *at) {
    size_t n = strlen(path), len = strlen(head) + 1;
    char *tmp = malloc(n + 5);
    if (!tmp) return;
    memcpy(tmp, path, n);
    memcpy(tmp + n, ".tmp", 5);
    FILE *f = fopen(tmp, "wb");
    if (f) {
        int ok = fwrite(head, 1, len, f) == len && fwrite(at, 1, at[g_icon], f) == at[g_icon];
        if (fclose(f) != 0) ok = 0;
        if (!ok || rename(tmp, path) != 0) remove(tmp);
    }
    free(tmp);
}

/* The icon from the app's own APK, bypassing any shape/theme the phone applies. */
static jobject own_icon(JNIEnv *E, jobject ri) {
    jobject ai = (*E)->GetObjectField(E, ri, j.activityInfo);
    jint id = (*E)->CallIntMethod(E, ai, j.getIconRes);
    if (!jex() && id) {
        jobject res = OBJ(j.pm, j.getResForApp, (*E)->GetObjectField(E, ai, j.appInfo));
        if (!jex() && res) {
            jobject d = OBJ(res, j.getDrawable, id, NULL);
            if (!jex() && d) return d;
        }
    }
    jobject d = OBJ(ri, j.loadIcon, j.pm);
    return jex() ? NULL : d;
}

static void draw_layer(JNIEnv *E, jobject d, int inset) {
    if (!d) return;
    VOID(d, j.setBounds, -inset, -inset, g_icon + inset, g_icon + inset);
    VOID(d, j.draw, j.iconCanvas);
    jex();
}

/* The "add apps" tile: a white cross. */
static uint32_t *plus_icon(JNIEnv *E) {
    AndroidBitmapInfo info;
    void *px;
    VOID(j.iconBmp, j.erase, (jint)0);
    if (AndroidBitmap_getInfo(E, j.iconBmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS
            || AndroidBitmap_lockPixels(E, j.iconBmp, &px) != ANDROID_BITMAP_RESULT_SUCCESS)
        return NULL;
    int mid_at = g_icon / 2, arm = g_icon / 4, half = g_icon / 28 + 1;
    for (int y = 0; y < g_icon; y++) {
        uint32_t *row = (uint32_t *)((uint8_t *)px + (size_t)y * info.stride);
        int dy = y > mid_at ? y - mid_at : mid_at - y;
        for (int x = 0; x < g_icon; x++) {
            int dx = x > mid_at ? x - mid_at : mid_at - x;
            if ((dx < half && dy < arm) || (dy < half && dx < arm)) row[x] = 0xffffffffu;
        }
    }
    AndroidBitmap_unlockPixels(E, j.iconBmp);
    return pack_bitmap(E, j.iconBmp, g_icon, g_icon);
}

/* Returns 1 if the app's APK had to be opened. The name is already known. */
static int render_app(JNIEnv *E, jobject ri, const char *name, uint32_t **icon, uint32_t **text) {
    if ((*E)->PushLocalFrame(E, 32)) { jex(); return 0; }
    int opened = 0;
    char *path = NULL, *head = NULL;          /* "path\nheader" from IconCache.entry */
    if (j.Cache && ri) {
        jstring s = (*E)->CallStaticObjectMethod(E, j.Cache, j.cacheEntry, g_act->clazz, ri,
                                                 (jint)g_icon);
        if (!jex() && s) {
            const char *u = (*E)->GetStringUTFChars(E, s, NULL);   /* this thread's E */
            if (u) { path = strdup(u); (*E)->ReleaseStringUTFChars(E, s, u); }
        }
        head = path ? strchr(path, '\n') : NULL;
        if (head) { *head++ = 0; *icon = load_icon(path, head); }
    }
    if (!ri) {
        *icon = plus_icon(E);
    } else if (!*icon) {
        opened = 1;
        jobject d = own_icon(E, ri);
        if (d) {
            VOID(j.iconBmp, j.erase, (jint)0);
            if (j.Adaptive && (*E)->IsInstanceOf(E, d, j.Adaptive)) {
                /* draw the two square layers ourselves, so no mask is applied;
                 * the visible area is the middle 72 of 108 units */
                jobject bg = OBJ(d, j.getBg);
                jex();
                draw_layer(E, bg, g_icon / 4);
                jobject fg = OBJ(d, j.getFg);
                jex();
                draw_layer(E, fg, g_icon / 4);
            } else {
                draw_layer(E, d, 0);
            }
            if (j.IconStyle && atomic_load(&a_styled)) {   /* don't cross into Java for nothing */
                (*E)->CallStaticVoidMethod(E, j.IconStyle, j.style, g_act->clazz, ri, j.iconBmp);
                jex();
            }
            *icon = pack_bitmap(E, j.iconBmp, g_icon, g_icon);
            if (*icon && head) save_icon(path, head, *icon);
        }
    }
    free(path);
    jobject lab = STR(name);
    if (!jex() && lab) {
        jobject cut = (*E)->CallStaticObjectMethod(E, j.TextUtils, j.ellipsize, lab, j.paint,
                                                   (double)(atomic_load(&a_labelw) - 4 * g_density),
                                                   j.truncEnd);
        if (!jex() && cut) {
            jstring s = OBJ(cut, j.toString);
            VOID(j.textBmp, j.erase, (jint)0);
            VOID(j.textCanvas, j.drawText, s, (double)(g_tw / 2.0f),
                 (double)(g_th / 2.0f + 12.0f * g_textscale * 0.35f), j.paint);
            if (!jex()) *text = pack_alpha(E, j.textBmp, g_tw, g_th);
        }
    }
    (*E)->PopLocalFrame(E, NULL);
    return opened;
}

/* ---------- the optional LZ4 layer ----------
 * A squeezed picture is {0, packed size, compressed size, LZ4 bytes...}. A packed one never starts with 0. */
static uint32_t *squeeze(uint32_t *p, int h) {
    size_t size = p[h];
    if (size < 64) return p;
    uint32_t *out = malloc(size);
    if (!out) return p;
    /* under an eighth saved is not worth unpacking again for every frame */
    size_t n = lz4_compress((const uint8_t *)p, size, (uint8_t *)(out + 3), size - size / 8 - 12);
    if (!n) { free(out); return p; }           /* not worth it: keep it as it is */
    out[0] = 0;
    out[1] = (uint32_t)size;
    out[2] = (uint32_t)n;
    free(p);
    uint32_t *fit = realloc(out, 12 + n);      /* hand the unused room back */
    return fit ? fit : out;
}

/* What to draw from: p itself, or p unpacked into the one scratch buffer. NULL if it can't. */
static const uint32_t *open_picture(const uint32_t *p) {
    if (p[0]) return p;
    size_t size = p[1];
    if (size > g_scratch_size) {
        uint32_t *more = realloc(g_scratch, size);
        if (!more) return NULL;
        g_scratch = more;
        g_scratch_size = size;
    }
    if (!lz4_decompress((const uint8_t *)(p + 3), p[2], (uint8_t *)g_scratch, size)) return NULL;
    return g_scratch;
}

static void free_scratch(void) {
    free(g_scratch);
    g_scratch = NULL;
    g_scratch_size = 0;
}

/* ---------- icon loader thread ---------- */
static int first_missing(int from, int to) {
    if (from < 0) from = 0;
    if (to > g_napps) to = g_napps;
    for (int i = from; i < to; i++)
        if (!g_apps[i].tried) return i;
    return -1;
}

/* On screen first, then the way we are scrolling, then behind. Call with apps_lock. */
static int next_wanted(void) {
    int a = g_first_row * g_row_cols, b = g_end_row * g_row_cols;
    int keep = g_keep * g_row_cols;
    if (b <= a) return -1;
    int i = first_missing(a, b);
    if (i < 0) i = g_row_dir >= 0 ? first_missing(b, b + keep) : first_missing(a - keep, a);
    if (i < 0) i = g_row_dir >= 0 ? first_missing(a - keep, a) : first_missing(b, b + keep);
    return i;
}

static void wake(void);

/* Gives freed native pages back to the system (Android 9+). */
static void release_pages(void) {
    if (sdk() < 28) return;
    void *libc = dlopen("libc.so", RTLD_NOW);
    int (*trim)(int, int) = libc ? (int (*)(int, int))dlsym(libc, "mallopt") : NULL;
    if (trim) trim(-101 /* M_PURGE */, 0);
}

/* Frees the other apps' Resources that loading icons pulled in, without waiting for Android. */
static void collect_garbage(JNIEnv *E) {
    jclass System = (*E)->FindClass(E, "java/lang/System");
    if (!jex() && System) {
        (*E)->CallStaticVoidMethod(E, System, (*E)->GetStaticMethodID(E, System, "gc", "()V"));
        jex();
        (*E)->DeleteLocalRef(E, System);
    }
}

/* Loading an icon opens another app's APK: far too slow to do between two frames. */
static void *loader_thread(void *arg) {
    (void)arg;
    JavaVM *vm = g_act->vm;
    JNIEnv *env;
    if ((*vm)->AttachCurrentThread(vm, (void *)&env, NULL) != 0) return NULL;
    atomic_store(&a_loader, ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS));
    int opened = 0;             /* APKs opened since the last clean-up */
    int owed = 0;               /* Keeping icons: ones on screen that have not been drawn yet */
    double told = 0;            /* when the screen was last asked to draw them */
    while (!atomic_load(&a_stop)) {
        apps_lock();
        int i = next_wanted();
        jobject ri = NULL;
        uint32_t gen = g_gen;
        char *name = NULL;
        int small = g_small, bits = g_bits, gray = g_gray;   /* a change bumps g_gen or re-drops */
        int lz = g_lz4;
        if (i >= 0) {
            g_apps[i].tried = 1;
            ri = (*env)->NewLocalRef(env, g_apps[i].ri);
            name = strdup(g_apps[i].label);
        }
        apps_unlock();
        if (i < 0) {
            if (opened) {                               /* the last, part batch */
                collect_garbage(env);
                release_pages();
                opened = 0;
            }
            if (owed) {
                owed = 0;
                atomic_store(&a_loaded, 1);
                wake();
            }
            int fd, events;
            void *data;
            ALooper_pollOnce(-1, &fd, &events, &data);
            continue;
        }
        uint32_t *icon = NULL;
        uint32_t *text = NULL;
        if (name) opened += render_app(env, ri, name, &icon, &text);
        if (ri) (*env)->DeleteLocalRef(env, ri);
        if (icon && small == 1) {           /* outside the lock: the screen need not wait */
            size_t px = (size_t)g_icon * g_icon;
            uint32_t *raw = unpack(icon, g_icon, g_icon, 4);
            uint16_t *s = raw ? malloc(px * 2) : NULL;
            free(icon);
            icon = NULL;                    /* never leave 32-bit where 16-bit is expected */
            if (s) {
                for (size_t k = 0; k < px; k++) {
                    uint32_t p = raw[k];
                    s[k] = 0;               /* 0 = see-through */
                    if (p >> 24) {
                        s[k] = to565(tone(p | 0xff000000u, bits, gray));
                        if (!s[k]) s[k] = 1;
                    }
                }
                icon = pack(s, (size_t)g_icon * 2, g_icon, g_icon, 2);
                free(s);
            }
            free(raw);
        }
        if (lz) {
            if (icon) icon = squeeze(icon, g_icon);
            if (text) text = squeeze(text, g_th);
        }
        apps_lock();
        /* the list may have changed, or the row scrolled far away, meanwhile */
        if (gen == g_gen && g_apps[i].tried) {
            if (icon) { free(g_apps[i].icon); g_apps[i].icon = icon; icon = NULL; }
            if (text) { free(g_apps[i].text); g_apps[i].text = text; text = NULL; }
        }
        int saver = g_saver;
        int from = g_first_row * g_row_cols, to = g_end_row * g_row_cols;
        int shown = i >= from && i < to, more = first_missing(from, to) >= 0;
        apps_unlock();
        free(icon); free(text); free(name);
        /* during a long run too: every other app's APK stays in memory until collected */
        if (opened >= GC_EVERY) {
            collect_garbage(env);
            release_pages();
            opened = 0;
        }
        /* Keeping icons: draw when the screen's icons are all in (or every 100 ms of a slow load),
         * and not at all for the rows loaded ahead */
        if (saver) {
            if (shown) owed = 1;
            if (!owed || (more && now() - told < 0.1)) continue;
            owed = 0;
            told = now();
        }
        atomic_store(&a_loaded, 1);
        wake();
    }
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

static void wake_loader(void) {
    ALooper *l = atomic_load(&a_loader);
    if (l) ALooper_wake(l);
}

/* ---------- actions ---------- */
static void start_intent(jobject it) {
    OBJ(it, j.addFlags, (jint)0x10200000); /* NEW_TASK | RESET_TASK_IF_NEEDED */
    VOID(g_act->clazz, j.startActivity, it);
}

static void launch(int i) {
    if (!g_apps[i].ri) {                       /* the + tile */
        VOID(g_act->clazz, j.pick, NULL);
        jex();
        return;
    }
    if ((*E)->PushLocalFrame(E, 16)) { jex(); return; }
    jobject it = (*E)->NewObject(E, j.Intent, j.intentNew, STR("android.intent.action.MAIN"));
    OBJ(it, j.addCategory, STR("android.intent.category.LAUNCHER"));
    OBJ(it, j.setClassName, STR(g_apps[i].pkg), STR(g_apps[i].cls));
    start_intent(it);
    if (jex()) g_check = 1;
    (*E)->PopLocalFrame(E, NULL);
}

static void app_info(int i) {
    if (!g_apps[i].ri) return;
    if ((*E)->PushLocalFrame(E, 16)) { jex(); return; }
    size_t len = strlen(g_apps[i].pkg);
    char *u = malloc(len + 9);
    if (u) {
        memcpy(u, "package:", 8);
        memcpy(u + 8, g_apps[i].pkg, len + 1);
        jobject it = (*E)->NewObject(E, j.Intent, j.intentNew,
                                     STR("android.settings.APPLICATION_DETAILS_SETTINGS"));
        OBJ(it, j.setData, (*E)->CallStaticObjectMethod(E, j.Uri, j.uriParse, STR(u)));
        start_intent(it);
        free(u);
    }
    jex();
    (*E)->PopLocalFrame(E, NULL);
}

/* ---------- layout ---------- */
static float max_scroll(void) {
    int rows = (g_napps + g_cols - 1) / g_cols;
    float m = (float)(g_padtop + rows * g_rowh + g_padbot - (g_H - g_top - g_bot));
    return m > 0 ? m : 0;
}

static void clamp_scroll(void) {
    float m = max_scroll();
    if (g_scroll > m) { g_scroll = m; g_vel = 0; }
    if (g_scroll < 0) { g_scroll = 0; g_vel = 0; }
}

/* Labels are cut to the cell width, so a new width means drawing them again. */
static void set_label_width(int width) {
    if (width == atomic_load(&a_labelw)) return;
    apps_lock();
    atomic_store(&a_labelw, width);
    for (int i = 0; i < g_napps; i++) {
        g_apps[i].tried = 0;          /* redo, but keep showing what we have */
    }
    g_gen++;
    apps_unlock();
    g_dirty = 1;
}

/* Where the icons may start: pushed right only as far as the letter bar needs. */
static int az_left(void) {
    if (!g_az_on) return g_edge;
    int need = (int)(AZ_DP * g_density) + AZ_GAP_PX;
    return g_edge > need ? g_edge : need;
}

static void relayout(int w, int h) {
    if (w <= 0 || h <= 0) return;
    if (w != g_W || h != g_H) g_dirty = 1;
    g_W = w; g_H = h;
    if (g_edge_on) {
        g_edge = g_edge_px > 0 ? g_edge_px : (int)(EDGE_DP * g_density);
        int most = (w - g_icon) / 2;               /* always leave one column of icons */
        if (g_edge > most) g_edge = most > 0 ? most : 0;
        g_left = az_left();
        int usable = w - g_left - g_edge;
        g_cols = (int)(usable / (84 * g_density));
        if (g_cols < 3) {                          /* wide strips: fewer columns */
            g_cols = (int)(usable / (60 * g_density));
            if (g_cols > 3) g_cols = 3;
            if (g_cols < 1) g_cols = 1;
        }
    } else {
        g_edge = EDGE_OFF_PX;
        g_left = az_left();
        g_cols = (int)((w - g_left - g_edge) / (96 * g_density));
        if (g_cols < 3) g_cols = 3;
    }
    if (g_cols > 8) g_cols = 8;
    g_cw = (w - g_left - g_edge) / g_cols;
    g_rowh = (int)(104 * g_density);
    g_padtop = (int)(12 * g_density);
    g_padbot = (int)(24 * g_density);
    int label = g_tw;
    if (g_az_on && label > g_cw) label = g_cw;   /* never over the bar */
    if (g_edge_on) {
        label = (int)(82 * g_density);
        if (label > g_cw) label = g_cw;
    }
    set_label_width(label);
}

static int hit(float x, float y) {
    if (y < g_top || y >= g_H - g_bot) return -1;
    float cy = y - g_top + g_scroll - g_padtop;
    if (x < g_left || x >= g_W - g_edge) return -1;
    if (cy < 0 || g_cw <= 0 || g_rowh <= 0) return -1;
    int c = (int)((x - g_left) / g_cw), r = (int)(cy / g_rowh);
    if (c >= g_cols) return -1;
    int i = r * g_cols + c;
    return i < g_napps ? i : -1;
}

/* ---------- drawing ---------- */
static inline uint32_t over(uint32_t s, uint32_t d) {
    uint32_t a = s >> 24;
    if (a == 255) return s;
    if (a == 0) return d;
    uint32_t ia = 255 - a, out = (a + ((d >> 24) * ia + 127) / 255) << 24;
    for (int sh = 0; sh < 24; sh += 8) {
        uint32_t t = ((d >> sh) & 255) * ia + 128;
        uint32_t c = ((s >> sh) & 255) + ((t + (t >> 8)) >> 8);
        out |= (c > 255 ? 255 : c) << sh;
    }
    return out;
}

#if defined(__ARM_NEON) && !defined(NO_NEON)
static inline int any8(uint8x8_t v) {              /* is any of the eight bytes set? */
    uint32x2_t w = vreinterpret_u32_u8(v);
    return (vget_lane_u32(w, 0) | vget_lane_u32(w, 1)) != 0;
}
/* over() for eight pixels of one channel: s + d * ia / 255, rounded and saturated */
static inline uint8x8_t over8(uint8x8_t s, uint8x8_t d, uint8x8_t ia) {
    uint16x8_t t = vmull_u8(d, ia);
    return vqadd_u8(s, vraddhn_u16(t, vrshrq_n_u16(t, 8)));
}
#endif

/* 16-bit screen: draw straight into it, converting only the pixels that need blending */
static inline uint32_t from565(uint16_t v) {
    uint32_t r = v >> 11, g = (v >> 5) & 63, b = v & 31;
    return 0xff000000u | ((b << 3 | b >> 2) << 16) | ((g << 2 | g >> 4) << 8) | (r << 3 | r >> 2);
}
static inline uint16_t mix565(uint32_t src, uint16_t under) {
    return to565(tone(over(src, from565(under)), g_bits, g_gray));
}
static inline uint16_t *row565(const ANativeWindow_Buffer *b, int y) {
    return (uint16_t *)b->bits + (size_t)y * b->stride;
}

/* eight pixels at a time on ARM; s need not be aligned */
static void over_row(uint32_t *d, const uint8_t *s, int n) {
    int c = 0;
#if defined(__ARM_NEON) && !defined(NO_NEON)
    for (; c + 8 <= n; c += 8) {
        uint8x8x4_t sp = vld4_u8(s + c * 4);
        if (!any8(sp.val[3])) continue;
        uint8x8x4_t dp = vld4_u8((const uint8_t *)(d + c));
        uint8x8_t ia = vmvn_u8(sp.val[3]);
        for (int k = 0; k < 4; k++) dp.val[k] = over8(sp.val[k], dp.val[k], ia);
        vst4_u8((uint8_t *)(d + c), dp);
    }
#endif
    for (; c < n; c++) d[c] = over(get32(s + c * 4), d[c]);
}

/* the same for white with coverage a */
static void white_row(uint32_t *d, const uint8_t *a, int n) {
    int c = 0;
#if defined(__ARM_NEON) && !defined(NO_NEON)
    for (; c + 8 <= n; c += 8) {
        uint8x8_t v = vld1_u8(a + c);              /* white: every channel is the alpha */
        if (!any8(v)) continue;
        uint8x8x4_t dp = vld4_u8((const uint8_t *)(d + c));
        uint8x8_t ia = vmvn_u8(v);
        for (int k = 0; k < 4; k++) dp.val[k] = over8(v, dp.val[k], ia);
        vst4_u8((uint8_t *)(d + c), dp);
    }
#endif
    for (; c < n; c++)
        if (a[c]) d[c] = over(a[c] * 0x01010101u, d[c]);
}

/* src is packed: 565 on a 16-bit screen, else RGBA. See-through stretches cost nothing. */
static void blit(const ANativeWindow_Buffer *b, const uint32_t *src, int sw, int sh, int x, int y) {
    int x0 = x < 0 ? -x : 0, y0 = y < 0 ? -y : 0;
    int x1 = x + sw > b->width ? b->width - x : sw;
    int y1 = y + sh > b->height ? b->height - y : sh;
    int bpp = b->format == FMT_565 ? 2 : 4;
    for (int r = y0; r < y1; r++) {
        const uint8_t *s = (const uint8_t *)src + src[r];
        for (int c = 0, n; c < x1; c += n) {
            int kind = *s & 0xc0;
            n = (*s++ & 63) + 1;
            if (kind == PACK_SKIP) continue;
            const uint8_t *v = s;
            s += kind == PACK_RUN ? bpp : n * bpp;
            int from = c > x0 ? c : x0, to = c + n < x1 ? c + n : x1;
            if (from >= to) continue;
            if (bpp == 2) {
                uint16_t *d = row565(b, y + r);
                for (int k = from; k < to; k++) {
                    uint16_t p = get16(kind == PACK_RUN ? v : v + (k - c) * 2);
                    if (p) d[x + k] = p;
                }
                continue;
            }
            uint32_t *d = (uint32_t *)b->bits + (size_t)(y + r) * b->stride;
            if (kind == PACK_RUN) {
                uint32_t p = get32(v);
                for (int k = from; k < to; k++) d[x + k] = over(p, d[x + k]);
            } else {
                over_row(d + (x + from), v + (from - c) * 4, to - from);
            }
        }
    }
}

static void blit_text(const ANativeWindow_Buffer *b, const uint32_t *src, int sw, int sh, int x, int y) {
    int x0 = x < 0 ? -x : 0, y0 = y < 0 ? -y : 0;
    int x1 = x + sw > b->width ? b->width - x : sw;
    int y1 = y + sh > b->height ? b->height - y : sh;
    for (int r = y0; r < y1; r++) {
        const uint8_t *s = (const uint8_t *)src + src[r];
        for (int c = 0, n; c < x1; c += n) {
            int kind = *s & 0xc0;
            n = (*s++ & 63) + 1;
            if (kind == PACK_SKIP) continue;
            const uint8_t *v = s;
            s += kind == PACK_RUN ? 1 : n;
            int from = c > x0 ? c : x0, to = c + n < x1 ? c + n : x1;
            if (from >= to) continue;
            if (b->format == FMT_565) {
                uint16_t *d = row565(b, y + r);
                for (int k = from; k < to; k++) {
                    uint8_t a = kind == PACK_RUN ? *v : v[k - c];
                    if (a == 255) d[x + k] = 0xffff;
                    else if (a) d[x + k] = mix565(a * 0x01010101u, d[x + k]);
                }
                continue;
            }
            uint32_t *d = (uint32_t *)b->bits + (size_t)(y + r) * b->stride;
            if (kind == PACK_RUN) {
                for (int k = from; k < to; k++) d[x + k] = over(*v * 0x01010101u, d[x + k]);
            } else {
                white_row(d + (x + from), v + (from - c), to - from);
            }
        }
    }
}

/* translucent white rounded rectangle: touch feedback */
static void highlight(const ANativeWindow_Buffer *b, int x, int y, int w, int h, int rad) {
    for (int r = 0; r < h; r++) {
        int py = y + r;
        if (py < 0 || py >= b->height) continue;
        int dy = r < rad ? rad - r : (r >= h - rad ? r - (h - rad - 1) : 0);
        for (int c = 0; c < w; c++) {
            int px = x + c;
            if (px < 0 || px >= b->width) continue;
            int dx = c < rad ? rad - c : (c >= w - rad ? c - (w - rad - 1) : 0);
            if (dx * dx + dy * dy > rad * rad) continue;
            if (b->format == FMT_565) {
                row565(b, py)[px] = mix565(0x1e1e1e1eu, row565(b, py)[px]);
                continue;
            }
            uint32_t *d = (uint32_t *)b->bits + (size_t)py * b->stride + px;
            *d = over(0x1e1e1e1eu, *d);
        }
    }
}

/* empty rows [from, to): see-through with the wallpaper on, else opaque black */
static void fill_background(const ANativeWindow_Buffer *b, int from, int to) {
    if (from < 0) from = 0;
    if (to > b->height) to = b->height;
    for (int y = from; y < to; y++) {
        if (b->format == FMT_565) {
            memset(row565(b, y), 0, (size_t)b->width * 2);
            continue;
        }
        uint32_t c = g_wall ? 0 : 0xff000000u;
        uint32_t *d = (uint32_t *)b->bits + (size_t)y * b->stride;
        for (int x = 0; x < b->width; x++) d[x] = c;
    }
}

static int letter_of(const char *s) {
    int c = (unsigned char)s[0];
    if (c >= 'a' && c <= 'z') return c - 'a';
    if (c >= 'A' && c <= 'Z') return c - 'A';
    return -1;
}

/* a quarter of the brightness, in place */
static void darken(const ANativeWindow_Buffer *b, int x, int y, int w, int h) {
    for (int py = y < 0 ? 0 : y; py < y + h && py < b->height; py++) {
        if (b->format == FMT_565) {
            uint16_t *s = row565(b, py);
            for (int px = x < 0 ? 0 : x; px < x + w && px < b->width; px++)
                s[px] = (s[px] >> 2) & 0x39e7;
            continue;
        }
        uint32_t *d = (uint32_t *)b->bits + (size_t)py * b->stride;
        for (int px = x < 0 ? 0 : x; px < x + w && px < b->width; px++)
            d[px] = ((192 + (d[px] >> 26)) << 24) | ((d[px] >> 2) & 0x003f3f3fu);
    }
}

/* vertical extent of the letters */
static void az_span(int height, int *top, int *span) {
    int pad = (int)(12 * g_density);
    *top = g_top + pad;
    *span = height - g_top - g_bot - 2 * pad;
    if (g_az_h > 0 && g_az_h < *span) {          /* shorter bar: keep it centred */
        *top += (*span - g_az_h) / 2;
        *span = g_az_h;
    }
    if (*span < 26) *span = 26;
}

static void draw_az(const ANativeWindow_Buffer *b, int oy, int height) {
    int top, span, w = (int)(AZ_DP * g_density);
    az_span(height, &top, &span);
    static int logged_top = -1, logged_span = -1;       /* the CI test reads this line */
    if (top != logged_top || span != logged_span) {
        logged_top = top; logged_span = span;
        __android_log_print(ANDROID_LOG_INFO, "AppDrawer", "az top=%d span=%d", top, span);
    }
    int scale = span / 26 / 9;
    if (scale > w / 8) scale = w / 8;
    if (scale < 1) scale = 1;
    for (int l = 0; l < 26; l++) {
        int x = (w - 5 * scale) / 2;
        int y = top + span * (2 * l + 1) / 52 - 7 * scale / 2 - oy;
        uint32_t color = (g_azdrag && l == g_az_last) ? 0xff00c0ffu : 0xffc0c0c0u;  /* yellow */
        for (int row = 0; row < 7 * scale; row++) {
            if (y + row < 0 || y + row >= b->height) continue;
            uint32_t *d = (uint32_t *)b->bits + (size_t)(y + row) * b->stride;
            for (int col = 0; col < 5 * scale; col++)
                if (AZ_FONT[l][row / scale] & (16 >> (col / scale))) {
                    if (b->format == FMT_565)
                        row565(b, y + row)[x + col] = to565(tone(color, g_bits, g_gray));
                    else d[x + col] = color;
                }
        }
    }
}

/* Jump to the letter under the finger. A letter with no apps moves nothing. */
static void az_jump(float y) {
    int top, span;
    az_span(g_H, &top, &span);
    int l = (int)((y - top) * 26 / span);
    if (l < 0) l = 0;
    else if (l > 25) l = 25;
    if (l == g_az_last) return;
    g_az_last = l;
    g_dirty = 1;
    int found = -1;
    apps_lock();
    for (int i = 0; i < g_napps && found < 0; i++)
        if (letter_of(g_apps[i].label) == l) found = i;
    apps_unlock();
    if (found < 0) {
        return;                              /* no app: stay exactly where we are */
    } else if (g_cols > 0) {
        g_scroll = (float)(found / g_cols * g_rowh);
        clamp_scroll();
        g_dim = l;
        g_dim_until = now() + AZ_DIM_S;
    }
}

/* Memory follows the screen, not the number of installed apps: drop the pixels of
 * apps more than g_keep rows above or below what is visible. */
static void trim_icons(int first_row, int end_row) {
    int from = (first_row - g_keep) * g_cols, to = (end_row + g_keep) * g_cols;
    /* Keeping icons, keep the top screen too: coming home starts there */
    int top = g_saver && g_keep > 0 ? (end_row - first_row + g_keep) * g_cols : 0;
    for (int i = 0; i < g_napps; i++) {
        App *a = &g_apps[i];
        if (i < top || (i >= from && i < to) || (!a->tried && !a->icon && !a->text)) continue;
        free(a->icon); free(a->text);
        a->icon = NULL; a->text = NULL;
        a->tried = 0;
    }
}

/* Draws the rows of the screen from oy down into b, which may be only a slice of it.
 * Returns the row after the last visible one. Call with apps_lock. */
static int draw_scene(const ANativeWindow_Buffer *b, int oy, int height, int sc, int first) {
    fill_background(b, 0, b->height);

    int m = (int)(8 * g_density);
    int r;
    for (r = first; ; r++) {
        int ty = g_top + g_padtop + r * g_rowh - sc;
        if (ty >= height || r * g_cols >= g_napps) break;
        ty -= oy;
        if (ty >= b->height || ty + g_rowh + g_th < 0) continue;     /* not in this slice */
        for (int c = 0; c < g_cols; c++) {
            int i = r * g_cols + c;
            if (i >= g_napps) break;
            int tx = g_left + c * g_cw;
            App *a = &g_apps[i];
            if (i == g_press)
                highlight(b, tx + m / 2, ty, g_cw - m, g_rowh - m, 2 * m);
            /* the height checks spare decompressing what this slice does not show */
            int iy = ty + m, ly = ty + m + g_icon + m / 2;
            if (a->icon && g_small == (b->format == FMT_565) && iy < b->height && iy + g_icon > 0) {
                const uint32_t *p = open_picture(a->icon);
                if (p) blit(b, p, g_icon, g_icon, tx + (g_cw - g_icon) / 2, iy);
            }
            if (a->text && ly < b->height && ly + g_th > 0) {
                const uint32_t *p = open_picture(a->text);
                if (p) blit_text(b, p, g_tw, g_th, tx + (g_cw - g_tw) / 2, ly);
            }
            if (g_dim >= 0 && letter_of(a->label) != g_dim)
                darken(b, tx, ty, g_cw, g_rowh);
        }
    }
    /* keep scrolled icons out from under the system bars */
    fill_background(b, -oy, g_top - oy);
    fill_background(b, height - g_bot - oy, height - oy);
    if (g_az_on) draw_az(b, oy, height);
    return r;
}

/* 16 and 64-bit buffers: draw a slice in 32-bit, then convert it into the window. */
static int draw_converted(const ANativeWindow_Buffer *b, int sc, int first) {
    if (g_band_w < b->width) {
        free(g_band);
        g_band = malloc((size_t)b->width * BAND_ROWS * 4);
        g_band_w = g_band ? b->width : 0;
    }
    int end = first;
    if (!g_band) return end;
    for (int oy = 0; oy < b->height; oy += BAND_ROWS) {
        ANativeWindow_Buffer band = *b;
        band.bits = g_band;
        band.stride = b->width;
        band.height = b->height - oy < BAND_ROWS ? b->height - oy : BAND_ROWS;
        end = draw_scene(&band, oy, b->height, sc, first);
        for (int y = 0; y < band.height; y++) {
            const uint32_t *s = g_band + (size_t)y * b->width;
            size_t at = (size_t)(oy + y) * b->stride;
            {
                uint16_t *d = (uint16_t *)b->bits + at * 4;
                for (int x = 0; x < b->width; x++, d += 4) {
                    uint32_t p = tone(s[x], g_bits, g_gray);
                    d[0] = g_half[p & 255];          d[1] = g_half[(p >> 8) & 255];
                    d[2] = g_half[(p >> 16) & 255];  d[3] = g_half[p >> 24];
                }
            }
        }
    }
    return end;
}

static void apply_format(void);

static void match_icons(int small) {
    if (small == g_small) return;
    apps_lock();
    g_small = small;
    for (int i = 0; i < g_napps; i++) {
        free(g_apps[i].icon);
        g_apps[i].icon = NULL;
        g_apps[i].tried = 0;
    }
    g_gen++;
    apps_unlock();
    if (small) { free(g_band); g_band = NULL; g_band_w = 0; }
    release_pages();
}

static void draw_frame(void) {
    ANativeWindow_Buffer b;
    g_dirty = 0;
    if (ANativeWindow_lock(g_win, &b, NULL) < 0) {
        if (g_bits == 64 && !g_no64) { g_no64 = 1; apply_format(); }  /* fall back to 32 */
        g_dirty = g_resumed;
        return;
    }
    int direct = b.format == 1 || b.format == 2;
    if (!direct && b.format != FMT_565 && b.format != FMT_FP16) {
        ANativeWindow_unlockAndPost(g_win);
        return;
    }
    relayout(b.width, b.height);
    clamp_scroll();
    match_icons(b.format == FMT_565);

    int sc = (int)g_scroll;
    int first = (sc - g_padtop) / g_rowh;
    if (first < 0) first = 0;
    int r;
    apps_lock();
    if (direct) {
        r = draw_scene(&b, 0, b.height, sc, first);
        if (g_gray || g_bits <= 16)            /* gray, or low colour over the wallpaper */
            for (int y = 0; y < b.height; y++) {
                uint32_t *d = (uint32_t *)b.bits + (size_t)y * b.stride;
                for (int x = 0; x < b.width; x++) d[x] = tone(d[x], g_bits, g_gray);
            }
    } else if (b.format == FMT_565) {
        r = draw_scene(&b, 0, b.height, sc, first);
    } else {
        r = draw_converted(&b, sc, first);
    }
    int moved = first != g_first_row || r != g_end_row || g_cols != g_row_cols;
    g_first_row = first; g_end_row = r; g_row_cols = g_cols; g_row_dir = g_scroll_dir;
    trim_icons(first, r);
    /* A settings or app-list change can drop icons without any row moving */
    int missing = first_missing(first * g_cols, r * g_cols) >= 0;
    apps_unlock();
    if (moved || missing) wake_loader();
    ANativeWindow_unlockAndPost(g_win);
    if (g_fpsid) (*E)->SetStaticIntField(E, g_fpscls, g_fpsid, ++g_frames);
}

/* ---------- input ---------- */
static void add_sample(double t, float y) {
    if (g_nsamp == NSAMP) {
        for (int i = 1; i < NSAMP; i++) g_samp[i - 1] = g_samp[i];   /* ranges overlap */
        g_nsamp--;
    }
    g_samp[g_nsamp].t = t;
    g_samp[g_nsamp].y = y;
    g_nsamp++;
}

/* Finger position at time t, interpolated between touch events. Touch and display
 * run at unrelated rates; using the newest event as is makes scrolling judder. */
static float finger_at(double t) {
    int i = g_nsamp - 1;
    if (t >= g_samp[i].t) return g_samp[i].y;
    while (i > 0 && g_samp[i - 1].t > t) i--;
    if (i == 0) return g_samp[0].y;
    double span = g_samp[i].t - g_samp[i - 1].t;
    float f = span > 0 ? (float)((t - g_samp[i - 1].t) / span) : 1;
    return g_samp[i - 1].y + (g_samp[i].y - g_samp[i - 1].y) * f;
}

static void drag_to(float y) {
    float before = g_scroll;
    g_scroll = g_scroll0 - (y - g_y0);
    clamp_scroll();
    if (g_scroll != before) g_scroll_dir = g_scroll > before ? 1 : -1;
}

static float fling_velocity(double tup) {
    if (g_nsamp < 2) return 0;
    int last = g_nsamp - 1, old = last;
    if (tup - g_samp[last].t > 0.08) return 0;
    while (old > 0 && g_samp[last].t - g_samp[old - 1].t <= 0.1) old--;
    double dt = g_samp[last].t - g_samp[old].t;
    if (dt < 0.005) return 0;
    float v = (float)(-(g_samp[last].y - g_samp[old].y) / dt);
    float lim = 4500 * g_density;
    return v > lim ? lim : (v < -lim ? -lim : v);
}

static void on_motion(AInputEvent *ev) {
    int action = AMotionEvent_getAction(ev) & AMOTION_EVENT_ACTION_MASK;
    float x = AMotionEvent_getX(ev, 0), y = AMotionEvent_getY(ev, 0);
    double t = (double)AMotionEvent_getEventTime(ev) * 1e-9;
    float slop = 8 * g_density;

    switch (action) {
    case AMOTION_EVENT_ACTION_DOWN:
        int az_top = 0, az_len = 0;
        if (g_az_on) az_span(g_H, &az_top, &az_len);
        /* above or below the letters the strip still scrolls */
        if (g_az_on && x < AZ_DP * g_density && y >= az_top && y < az_top + az_len) {
            g_azdrag = 1; g_az_last = -1; g_vel = 0; g_touching = 0; g_press = -1;
            az_jump(y);
            g_dirty = 1;
            break;
        }
        g_azdrag = 0;
        g_caught = g_vel > 80 || g_vel < -80;   /* touch only stops a fling */
        g_vel = 0;
        g_touching = 1; g_dragging = 0; g_longfired = 0;
        g_x0 = x; g_y0 = y; g_scroll0 = g_scroll; g_tdown = now();
        g_nsamp = 0; add_sample(t, y);
        g_press = g_caught ? -1 : hit(x, y);
        g_dirty = 1;
        break;
    case AMOTION_EVENT_ACTION_MOVE:
        if (g_azdrag) { az_jump(y); break; }
        if (!g_touching) break;
        add_sample(t, y);
        if (!g_dragging && (y - g_y0 > slop || g_y0 - y > slop || x - g_x0 > slop || g_x0 - x > slop)) {
            g_dragging = 1; g_press = -1; g_y0 = y; g_scroll0 = g_scroll; g_tdrag = t;
            g_dim = -1;                          /* scrolling lifts the darkness */
            g_dirty = 1;
        }
        if (g_dragging) g_dirty = 1;             /* the next frame moves the list */
        break;
    case AMOTION_EVENT_ACTION_UP:
        if (g_azdrag) {
            g_azdrag = 0;
            if (g_dim >= 0) g_dim_until = now() + AZ_DIM_S;
            g_dirty = 1;
            break;
        }
        if (!g_touching) break;
        g_touching = 0;
        if (g_dragging) {
            drag_to(y);
            g_vel = fling_velocity(t);
            if (g_vel != 0) g_scroll_dir = g_vel > 0 ? 1 : -1;
            g_tanim = now();
        } else if (!g_longfired && !g_caught) {
            int i = hit(x, y);
            if (i >= 0) launch(i);
        }
        g_press = -1; g_dirty = 1;
        break;
    case AMOTION_EVENT_ACTION_POINTER_UP: {
        int up = (AMotionEvent_getAction(ev) & AMOTION_EVENT_ACTION_POINTER_INDEX_MASK)
                 >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
        if (up != 0 || !g_touching) break;       /* we follow pointer 0 */
        float nx = AMotionEvent_getX(ev, 1), ny = AMotionEvent_getY(ev, 1);
        g_x0 += nx - x; g_y0 += ny - y;          /* carry on from the other finger */
        g_nsamp = 0; add_sample(t, ny);
        g_press = -1;
        break;
    }
    case AMOTION_EVENT_ACTION_CANCEL:
        g_touching = 0; g_dragging = 0; g_azdrag = 0; g_press = -1; g_dirty = 1;
        break;
    case AMOTION_EVENT_ACTION_SCROLL:           /* mouse wheel / trackpad */
        g_scroll -= AMotionEvent_getAxisValue(ev, AMOTION_EVENT_AXIS_VSCROLL, 0) * 64 * g_density;
        clamp_scroll();
        g_dim = -1;
        g_dirty = 1;
        break;
    }
}

static void drain_input(void) {
    AInputEvent *ev;
    while (g_q && AInputQueue_getEvent(g_q, &ev) >= 0) {
        if (AInputQueue_preDispatchEvent(g_q, ev)) continue;
        int handled = 0, type = AInputEvent_getType(ev);
        if (type == AINPUT_EVENT_TYPE_MOTION) {
            on_motion(ev);
            handled = 1;
        } else if (type == AINPUT_EVENT_TYPE_KEY && AKeyEvent_getKeyCode(ev) == AKEYCODE_BACK) {
            if (!g_secret && AKeyEvent_getAction(ev) == AKEY_EVENT_ACTION_UP) { g_scroll = 0; g_vel = 0; g_dirty = 1; }
            handled = !g_secret;                /* a home screen never "exits" */
        }
        AInputQueue_finishEvent(g_q, ev, handled);
    }
}

/* How much of our full-window surface sits under the system bars. */
static void update_insets(int ctop, int cbot) {
    int top = ctop, bot = (cbot > 0 && g_H > cbot) ? g_H - cbot : 0;
    if (sdk() < 23) {                       /* the content rect is all there is */
        if (top < 0 || top > g_H / 4) top = 0;
        if (bot < 0 || bot > g_H / 4) bot = 0;
        if (top != g_top || bot != g_bot) { g_top = top; g_bot = bot; g_dirty = 1; }
        return;
    }
    if ((*E)->PushLocalFrame(E, 8)) { jex(); return; }
    jobject win = OBJ(g_act->clazz, j.getWindow);
    jobject decor = (!jex() && win) ? OBJ(win, j.getDecor) : NULL;
    jobject in = (!jex() && decor) ? OBJ(decor, j.getInsets) : NULL;
    if (!jex() && in) {
        int t = (*E)->CallIntMethod(E, in, j.insetTop);
        int m = (*E)->CallIntMethod(E, in, j.insetBottom);
        if (t > top) top = t;
        if (m > bot) bot = m;
    }
    jex();
    (*E)->PopLocalFrame(E, NULL);
    if (top < 0 || top > g_H / 4) top = 0;
    if (bot < 0 || bot > g_H / 4) bot = 0;
    if (top != g_top || bot != g_bot) { g_top = top; g_bot = bot; g_dirty = 1; }
}

static int animating(void) { return g_vel != 0 && g_resumed; }

/* Advance to now and draw. */
static void frame(void) {
    if (!g_win || g_quit) return;
    double t = now();
    if (g_period > 0) {
        if (t < g_next - 0.002) return;              /* too soon; stays wanted */
        g_next += g_period;
        if (g_next < t) g_next = t + g_period;
    }
    int behind = 0;
    if (animating()) {
        float dt = (float)(t - g_tanim);
        float most = g_period > 0.025 ? (float)(2 * g_period) : 0.05f;
        if (dt > most) dt = most;
        float keep = expf(-3.0f * dt);
        g_scroll += g_vel * (1 - keep) / 3.0f;        /* exact for any frame length */
        g_vel *= keep;
        if (g_vel < 20 * g_density && g_vel > -20 * g_density) g_vel = 0;
        clamp_scroll();
        g_dirty = 1;
    } else if (g_touching && g_dragging) {
        double at = t - 0.005;
        if (at < g_tdrag) at = g_tdrag;
        drag_to(finger_at(at));
        behind = at < g_samp[g_nsamp - 1].t;          /* finish the move next frame */
    }
    g_tanim = t;
    if (g_dirty) draw_frame();
    if (behind) g_dirty = 1;
}

static int wants_frame(void) { return g_win && !g_quit && (g_dirty || animating()); }

static void on_vsync(long unused, void *data) {
    (void)unused; (void)data;
    g_frame_pending = 0;
    frame();
}

/* Draw on the next vsync where we can; otherwise now, paced by the window's buffers. */
static void schedule(void) {
    if (!wants_frame()) return;
    if (!g_chor) { frame(); return; }
    if (!g_frame_pending) {
        g_frame_pending = 1;
        g_post_frame(g_chor, on_vsync, NULL);
    }
}

static void init_choreographer(void) {
    g_chor = NULL;
    g_set_rate = NULL;
    if (sdk() >= 30) {
        void *android = dlopen("libandroid.so", RTLD_NOW);
        if (android) g_set_rate = (int32_t (*)(ANativeWindow *, float, int8_t))
            dlsym(android, "ANativeWindow_setFrameRate");
    }
    if (sdk() < 24) return;
    void *lib = dlopen("libandroid.so", RTLD_NOW);
    if (!lib) return;
    AChoreographer *(*get)(void) = (AChoreographer *(*)(void))dlsym(lib, "AChoreographer_getInstance");
    g_post_frame = (void (*)(AChoreographer *, void (*)(long, void *), void *))
        dlsym(lib, "AChoreographer_postFrameCallback");
    if (get && g_post_frame) g_chor = get();
}

static void start_dock(const char *action);
static void apply_frame_rate(void);
static void release_memory(void);
static void trim_for_pressure(void);
static void check_look(void);

/* One pass: sync with the UI thread, handle input, ask for a frame. */
static void service(void) {
    lock();
    ANativeWindow *w = s_win;
    AInputQueue *q = s_q;
    int resumed = s_resumed, redraw = s_redraw, evt = s_resume_evt;
    g_quit = s_quit;
    int lowmem = s_lowmem, config = s_config, recheck = s_recheck;
    int ctop = s_ctop, cbot = s_cbot;
    s_redraw = 0; s_resume_evt = 0; s_lowmem = 0; s_config = 0; s_recheck = 0;
    unlock();

    if (w != g_win) {
        g_win = w;
        if (w) apply_format();
        g_dirty = 1;
        atomic_store(&a_win, w);
        if (w) apply_frame_rate();
        else if (!g_quit) release_memory();     /* another app is up */
    }
    if (q != g_q) {
        if (g_q) AInputQueue_detachLooper(g_q);
        g_q = q;
        if (q) AInputQueue_attachLooper(q, g_lp, 1, NULL, NULL);
        atomic_store(&a_q, q);
    }
    if (evt) {   /* coming back to the home screen: start at the top, re-check apps */
        g_check = 1; g_scroll = 0; g_vel = 0; g_touching = 0; g_dragging = 0; g_press = -1;
        g_azdrag = 0; g_dim = -1;
    }
    if (g_resumed && !resumed && !g_quit && !g_secret)   /* leaving home: the dock may auto-hide */
        start_dock("app.mrgemstar.appdrawer.DOCK_AWAY");
    g_resumed = resumed;
    if (lowmem) trim_for_pressure();
    if (config) check_look();
    if (recheck) g_check = 1;
    if (redraw) g_dirty = 1;
    if (atomic_exchange(&a_loaded, 0)) g_dirty = 1;
    if (g_win) relayout(ANativeWindow_getWidth(g_win), ANativeWindow_getHeight(g_win));

    if (g_win && redraw) update_insets(ctop, cbot);

    drain_input();

    if (g_dim >= 0 && !g_azdrag && now() >= g_dim_until) { g_dim = -1; g_dirty = 1; }

    if (g_touching && !g_dragging && !g_longfired && g_press >= 0 && now() - g_tdown >= 0.5) {
        g_longfired = 1;
        app_info(g_press);
        g_press = -1;
        g_dirty = 1;
    }
    schedule();
}

/* (Re)start the dock; it stops itself if its permissions are missing. */
static void start_dock(const char *action) {
    if ((*E)->PushLocalFrame(E, 8)) { jex(); return; }
    jobject it = (*E)->NewObject(E, j.Intent, j.intentNew,
                                 STR(g_secret ? "app.mrgemstar.appdrawer.DOCK_AWAY" : action));
    OBJ(it, j.setClassName, STR(SELF_PKG), STR(SELF_PKG ".DockService"));
    jclass Act = (*E)->GetObjectClass(E, g_act->clazz);
    OBJ(g_act->clazz, mid(Act, "startService",
                          "(Landroid/content/Intent;)Landroid/content/ComponentName;"), it);
    jex();
    (*E)->PopLocalFrame(E, NULL);
}

/* 16-bit halves the screen buffers; it has no alpha, so not with the wallpaper. */
static int window_format(void) {
    if (g_bits == 64 && !g_no64 && sdk() >= 28) return FMT_FP16;
    if ((g_bits <= 16 || g_gray) && !g_wall) return FMT_565;
    return g_wall ? 1 : 2;
}

static void apply_format(void) {
    int format = window_format();
    apps_lock();
    if (!g_saver || g_bits != g_tbits || g_gray != g_tgray) g_small = -1;   /* re-tone the icons */
    g_tbits = g_bits; g_tgray = g_gray;
    apps_unlock();
    ANativeActivity_setWindowFormat(g_act, format);
    if (g_win) {
        ANativeWindow_setBuffersGeometry(g_win, 0, 0, format);
        if (sdk() >= 28) {                     /* say how 64-bit values are to be read */
            void *lib = dlopen("libandroid.so", RTLD_NOW);
            int32_t (*space)(ANativeWindow *, int32_t) = lib ? (int32_t (*)(ANativeWindow *, int32_t))
                dlsym(lib, "ANativeWindow_setBuffersDataSpace") : NULL;
            if (space) space(g_win, format == FMT_FP16 ? SCRGB_DATASPACE : 0);
        }
    }
    g_dirty = 1;
}

static void apply_wallpaper(void) {
    ANativeActivity_setWindowFlags(g_act, g_wall ? 0x00100000u : 0, g_wall ? 0 : 0x00100000u);
    apply_format();
}

/* Frees every picture; the loader starts again from nothing. Call with apps_lock. */
static void drop_icons(void) {
    for (int i = 0; i < g_napps; i++) {
        free(g_apps[i].icon); free(g_apps[i].text);
        g_apps[i].icon = NULL; g_apps[i].text = NULL;
        g_apps[i].tried = 0;
    }
    g_gen++;
}

static void free_buffers(void) {
    free(g_band);
    g_band = NULL; g_band_w = 0;
    free_scratch();
}

static void drop_everything(void) {
    apps_lock();
    g_first_row = g_end_row = 0;               /* nothing for the loader to fetch */
    drop_icons();
    apps_unlock();
    free_buffers();
    collect_garbage(E);
    release_pages();
}

/* The home screen is gone: give its pixels back now instead of at Android's leisure.
 * When keeping, icons stay and we leave Java's memory to Java. */
static void release_memory(void) {
    if (g_saver) free_buffers();
    else drop_everything();
}

/* Android is short of memory: keep only what is on screen until the next time we come home. */
static void trim_for_pressure(void) {
    if (g_saver && !g_win) {                   /* kept while away: now they have to go */
        drop_everything();
        return;
    }
    apps_lock();
    g_keep = 0;
    trim_icons(g_first_row, g_end_row);
    apps_unlock();
    free_buffers();
    collect_garbage(E);
    release_pages();
}

/* Language or dark mode may have changed. Kept icons and names would be out of date. */
static void check_look(void) {
    if (!j.Cache || (*E)->PushLocalFrame(E, 8)) { jex(); return; }
    jstring s = (*E)->CallStaticObjectMethod(E, j.Cache, j.cacheLook, g_act->clazz);
    if (!jex() && s) {
        char *look = dup_jstr(s);
        if (look && g_look && strcmp(look, g_look) && g_saver) {
            apps_lock();
            drop_icons();
            apps_unlock();
            g_relabel = 1; g_check = 1; g_dirty = 1;
        }
        free(g_look);
        g_look = look;
    }
    (*E)->PopLocalFrame(E, NULL);
}

/* The fastest refresh rate the screen offers. */
static int max_refresh(void) {
    float best = 60;
    if ((*E)->PushLocalFrame(E, 24)) { jex(); return 60; }
    jclass Act = (*E)->GetObjectClass(E, g_act->clazz);
    jobject wm = OBJ(g_act->clazz, mid(Act, "getWindowManager", "()Landroid/view/WindowManager;"));
    jobject display = OBJ(wm, mid(cls("android/view/WindowManager"), "getDefaultDisplay",
                                  "()Landroid/view/Display;"));
    if (!jex() && display) {
        jclass Display = cls("android/view/Display");
        float now_rate = (*E)->CallFloatMethod(E, display, mid(Display, "getRefreshRate", "()F"));
        if (!jex() && now_rate > 1) best = now_rate;
        if (sdk() >= 23) {
            jobjectArray modes = OBJ(display, mid(Display, "getSupportedModes",
                                                  "()[Landroid/view/Display$Mode;"));
            if (!jex() && modes) {
                jmethodID rate = mid(cls("android/view/Display$Mode"), "getRefreshRate", "()F");
                int n = (*E)->GetArrayLength(E, modes);
                for (int i = 0; i < n && i < 16; i++) {
                    float r = (*E)->CallFloatMethod(E,
                        (*E)->GetObjectArrayElement(E, modes, i), rate);
                    if (!jex() && r > best) best = r;
                }
            }
        }
    }
    (*E)->PopLocalFrame(E, NULL);
    return (int)(best + 0.5f);
}

static void apply_frame_rate(void) {
    if (g_win && g_set_rate && g_fps > 0) g_set_rate(g_win, (float)g_fps, 0);
}

/* chosen <= 0: first use, the screen's full rate */
static void set_fps(int chosen) {
    int max = max_refresh();
    if (chosen <= 0) chosen = max;
    if (chosen > max) chosen = max;
    if (chosen < 5) chosen = 5;
    g_fps = chosen;
    g_period = chosen < max ? 1.0 / chosen : 0;
    apply_frame_rate();
}

/* The edge settings, written by DockSettings.java. */
static void read_prefs(void) {
    if ((*E)->PushLocalFrame(E, 24)) { jex(); return; }
    jclass Act = (*E)->GetObjectClass(E, g_act->clazz);
    jobject prefs = OBJ(g_act->clazz, mid(Act, "getSharedPreferences",
        "(Ljava/lang/String;I)Landroid/content/SharedPreferences;"), STR("dock"), (jint)0);
    if (!jex() && prefs) {
        jclass Prefs = cls("android/content/SharedPreferences");
        int on = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("edge_on"), 1) != 0;
        int px = (*E)->CallIntMethod(E, prefs,
            mid(Prefs, "getInt", "(Ljava/lang/String;I)I"), STR("edge_px"), (jint)-1);
        int az = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("az_on"), 1) != 0;
        int az_h = (*E)->CallIntMethod(E, prefs,
            mid(Prefs, "getInt", "(Ljava/lang/String;I)I"), STR("az_h"), (jint)-1);
        int wall = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("wallpaper"), 0) != 0;
        atomic_store(&a_styled, (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("icons_on"), 0) != 0);
        int rev = (*E)->CallIntMethod(E, prefs,
            mid(Prefs, "getInt", "(Ljava/lang/String;I)I"), STR("icon_rev"), (jint)0);
        int unload = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("unload"), 1) != 0;
        int fps = (*E)->CallIntMethod(E, prefs,
            mid(Prefs, "getInt", "(Ljava/lang/String;I)I"), STR("fps"), (jint)-1);
        int lz = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("lz4_on"), 0) != 0;
        int depth_on = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("depth_on"), 0) != 0;
        int depth = (*E)->CallIntMethod(E, prefs,
            mid(Prefs, "getInt", "(Ljava/lang/String;I)I"), STR("depth"), (jint)16);
        int gray = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("gray_on"), 0) != 0;
        /* keeping icons is what the "Unload unfocused icons" switch turns OFF; it starts out on */
        int saver = (*E)->CallBooleanMethod(E, prefs,
            mid(Prefs, "getBoolean", "(Ljava/lang/String;Z)Z"), STR("cpu_saver_on"), 1) == 0;
        if (!jex()) {
            g_unload = unload;
            apps_lock();
            g_saver = saver;
            atomic_store(&a_saver, saver);
            g_keep = unload ? KEEP_ROWS_UNLOAD : KEEP_ROWS;
            apps_unlock();
            set_fps(fps);
            if (!saver) g_dirty = 1;   /* when keeping, only real changes below redraw */
        }
        if (!jex() && lz != g_lz4) {           /* load everything again in the chosen form */
            apps_lock();
            g_lz4 = lz;
            for (int i = 0; i < g_napps; i++) {
                free(g_apps[i].icon); free(g_apps[i].text);
                g_apps[i].icon = NULL; g_apps[i].text = NULL;
                g_apps[i].tried = 0;
            }
            g_gen++;
            apps_unlock();
            if (!lz) free_scratch();
            g_dirty = 1;
        }
        if (!jex() && rev != g_rev) {          /* redraw icons, old ones stay until ready */
            g_rev = rev;
            apps_lock();
            for (int i = 0; i < g_napps; i++) g_apps[i].tried = 0;
            g_gen++;
            apps_unlock();
            g_dirty = 1;
        }
        if (!jex()) {
            int bits = depth_on ? depth : 32;
            gray = gray && !depth_on;           /* only one of the two at a time */
            if (bits != g_bits || gray != g_gray) { g_bits = bits; g_gray = gray; apply_format(); }
        }
        if (!jex() && wall != g_wall) { g_wall = wall; apply_wallpaper(); }
        if (!jex() && (on != g_edge_on || px != g_edge_px || az != g_az_on || az_h != g_az_h)) {
            g_edge_on = on; g_edge_px = px; g_az_on = az; g_az_h = az_h; g_dirty = 1;
            g_azdrag = 0; g_dim = -1;
        }
    }
    (*E)->PopLocalFrame(E, NULL);
}

static void refresh_apps(void) {
    int n;
    App *a = query_apps(&n);
    if (!a) return;
    if (j.Cache) {                              /* new names: let go of those APKs */
        int opened = (*E)->CallStaticBooleanMethod(E, j.Cache, j.cacheOpened);
        if (!jex() && opened) { collect_garbage(E); release_pages(); }
    }
    g_relabel = 0;
    uint64_t sig = 14695981039346656037ULL;
    for (int i = 0; i < n; i++) {
        sig = hash_str(hash_str(hash_str(sig, a[i].pkg), a[i].cls), a[i].label);
        if (g_saver && a[i].src) sig = hash_str(sig, a[i].src);   /* updated: a new icon */
    }
    if (g_apps && sig == g_sig) { free_apps(a, n); return; }

    apps_lock();
    for (int i = 0; i < n; i++)            /* keep already rendered icons */
        for (int k = 0; k < g_napps; k++)
            if (!strcmp(a[i].pkg, g_apps[k].pkg) && !strcmp(a[i].cls, g_apps[k].cls) &&
                !strcmp(a[i].label, g_apps[k].label) &&
                (!g_saver || (a[i].src && g_apps[k].src && !strcmp(a[i].src, g_apps[k].src)))) {
                a[i].icon = g_apps[k].icon; g_apps[k].icon = NULL;
                a[i].text = g_apps[k].text; g_apps[k].text = NULL;
                /* half-loaded and out-of-date ones start over */
                a[i].tried = g_apps[k].tried && (a[i].icon || a[i].text);
                break;
            }
    free_apps(g_apps, g_napps);
    g_apps = a; g_napps = n; g_sig = sig;
    g_gen++;
    apps_unlock();
    g_press = -1; g_dirty = 1;   /* the loader renders icons only for rows near the screen */
}

static void *render_thread(void *arg) {
    (void)arg;
    JavaVM *vm = g_act->vm;
    if ((*vm)->AttachCurrentThread(vm, (void *)&E, NULL) != 0) {
        LOGE("AttachCurrentThread failed");
        return NULL;
    }
    g_lp = ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);
    atomic_store(&a_looper, g_lp);
    init_jni();
    init_choreographer();
    read_prefs();
    check_look();
    int loading = pthread_create(&g_loader, NULL, loader_thread, NULL) == 0;
    if (!loading) LOGE("no icon loader thread");

    service();
    while (!g_quit) {
        if (g_check && g_win && g_resumed) {
            g_check = 0;
            start_dock("app.mrgemstar.appdrawer.DOCK");
            read_prefs();
            refresh_apps();
            service();
            continue;
        }
        int timeout = -1;
        if (!g_chor && wants_frame()) {
            double wait = g_period > 0 ? g_next - 0.002 - now() : 0;
            timeout = wait > 0 ? (int)(wait * 1000) + 1 : 0;
        } else if (g_touching && !g_dragging && !g_longfired && g_press >= 0) {
            timeout = (int)((0.5 - (now() - g_tdown)) * 1000) + 1;
            if (timeout < 1) timeout = 1;
        }
        if (g_dim >= 0 && !g_azdrag) {           /* wake up to lift the darkness */
            int left = (int)((g_dim_until - now()) * 1000) + 1;
            if (left < 1) left = 1;
            if (timeout < 0 || left < timeout) timeout = left;
        }
        int fd, events;
        void *data;
        ALooper_pollOnce(timeout, &fd, &events, &data);
        service();
    }

    if (g_q) AInputQueue_detachLooper(g_q);
    atomic_store(&a_q, NULL);
    atomic_store(&a_win, NULL);
    atomic_store(&a_stop, 1);
    wake_loader();
    if (loading) pthread_join(g_loader, NULL);
    free_apps(g_apps, g_napps);
    g_apps = NULL; g_napps = 0;
    free(g_band);
    g_band = NULL; g_band_w = 0;
    free_scratch();
    free(g_look);
    g_look = NULL;
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

/* ---------- UI thread callbacks ---------- */
static void wake(void) {
    ALooper *l = atomic_load(&a_looper);
    if (l) ALooper_wake(l);
}
static void post_redraw(void) { lock(); s_redraw = 1; unlock(); wake(); }

static void on_low_memory(ANativeActivity *a) { (void)a; lock(); s_lowmem = 1; unlock(); wake(); }
static void on_resume(ANativeActivity *a) {
    (void)a; lock(); s_resumed = 1; s_redraw = 1; s_resume_evt = 1; unlock(); wake();
}
static void on_pause(ANativeActivity *a) { (void)a; lock(); s_resumed = 0; unlock(); wake(); }
static void on_focus(ANativeActivity *a, int f) {
    (void)a;
    if (f && atomic_load(&a_secret)) { lock(); s_recheck = 1; unlock(); wake(); }
    if (!atomic_load(&a_saver)) post_redraw();   /* focus alone changes nothing we draw */
}
static void on_config(ANativeActivity *a) {
    (void)a; lock(); s_redraw = 1; s_config = 1; unlock(); wake();
}
static void on_win_created(ANativeActivity *a, ANativeWindow *w) {
    (void)a; lock(); s_win = w; s_redraw = 1; unlock(); wake();
}
static void on_win_changed(ANativeActivity *a, ANativeWindow *w) { (void)a; (void)w; post_redraw(); }
static void on_win_destroyed(ANativeActivity *a, ANativeWindow *w) {
    (void)a; (void)w;
    lock(); s_win = NULL; unlock(); wake();
    /* don't return while the render thread may still touch the window */
    for (int i = 0; i < 3000 && atomic_load(&a_win) != NULL; i++) usleep(1000);
}
static void on_queue_created(ANativeActivity *a, AInputQueue *q) {
    (void)a; lock(); s_q = q; unlock(); wake();
}
static void on_queue_destroyed(ANativeActivity *a, AInputQueue *q) {
    (void)a; (void)q;
    lock(); s_q = NULL; unlock(); wake();
    for (int i = 0; i < 3000 && atomic_load(&a_q) != NULL; i++) usleep(1000);
}
static void on_destroy(ANativeActivity *a) {
    (void)a;
    lock(); s_quit = 1; unlock(); wake();
    pthread_join(g_thread, NULL);
}

static void on_content_rect(ANativeActivity *a, const ARect *r) {
    (void)a; lock(); s_ctop = r->top; s_cbot = r->bottom; s_redraw = 1; unlock(); wake();
}

__attribute__((visibility("default")))
void ANativeActivity_onCreate(ANativeActivity *a, void *saved, size_t saved_size) {
    (void)saved; (void)saved_size;
    /* the process may be reused for a new activity instance: reset everything */
    g_act = a;
    E = NULL; g_lp = NULL; g_win = NULL; g_q = NULL;
    g_resumed = g_quit = g_dirty = 0; g_check = 1;
    g_W = g_H = 0; g_scroll = g_vel = 0; g_touching = 0; g_press = -1;
    s_win = NULL; s_q = NULL;
    s_resumed = s_redraw = s_resume_evt = s_quit = s_lowmem = s_config = s_recheck = 0;
    s_ctop = s_cbot = 0; g_top = g_bot = 0;
    atomic_store(&a_win, NULL);
    atomic_store(&a_q, NULL);
    atomic_store(&a_looper, NULL);
    atomic_store(&a_loader, NULL);
    atomic_store(&a_loaded, 0);
    atomic_store(&a_stop, 0);
    atomic_store(&a_styled, 0);
    g_dragging = 0; g_frame_pending = 0; g_first_row = g_end_row = 0;
    g_edge_on = 1; g_edge_px = -1; g_wall = 0;
    g_bits = 32; g_gray = 0; g_no64 = 0; g_lz4 = 0;
    g_saver = 0; g_tbits = 32; g_tgray = 0; g_relabel = 0; g_look = NULL;
    atomic_store(&a_saver, 0);
    g_secret = 0; atomic_store(&a_secret, 0);
    color_tables();
    g_unload = 1; g_keep = KEEP_ROWS_UNLOAD; g_fps = 0; g_period = g_next = 0;
    g_az_on = 1; g_az_h = -1; g_azdrag = 0; g_dim = -1;
    atomic_store(&a_labelw, 0);

    ANativeActivityCallbacks *c = a->callbacks;
    c->onResume = on_resume;
    c->onPause = on_pause;
    c->onLowMemory = on_low_memory;
    c->onDestroy = on_destroy;
    c->onWindowFocusChanged = on_focus;
    c->onConfigurationChanged = on_config;
    c->onNativeWindowCreated = on_win_created;
    c->onNativeWindowResized = on_win_changed;
    c->onNativeWindowRedrawNeeded = on_win_changed;
    c->onNativeWindowDestroyed = on_win_destroyed;
    c->onInputQueueCreated = on_queue_created;
    c->onInputQueueDestroyed = on_queue_destroyed;
    c->onContentRectChanged = on_content_rect;

    if (pthread_create(&g_thread, NULL, render_thread, NULL) != 0) LOGE("pthread_create failed");
}
