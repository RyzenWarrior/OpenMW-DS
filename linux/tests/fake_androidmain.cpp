// Test stand-in for androidmain.cpp: the same JNI shapes the real file uses (sink install,
// a String callback, an image callback with ints/floats/bytes, setters and getters).
#include <jni.h>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

static JavaVM* g_vm = nullptr;
static jclass g_cls = nullptr;
static jmethodID g_line = nullptr, g_tex = nullptr, g_hud = nullptr;
std::atomic<bool> g_dsMap{false};
std::mutex g_cmdMutex;
std::vector<std::string> g_cmds;

extern "C" JNIEXPORT void JNICALL Java_org_openmw_EngineActivity_installCompanionSink(JNIEnv* env, jobject /*thiz*/)
{
    env->GetJavaVM(&g_vm);
    jclass cls = env->FindClass("org/openmw/EngineActivity");
    g_cls = static_cast<jclass>(env->NewGlobalRef(cls));
    g_line = env->GetStaticMethodID(g_cls, "onCompanionLine", "(Ljava/lang/String;)V");
    g_tex = env->GetStaticMethodID(g_cls, "onCompanionMapTexture", "(IIIIIFFFFF[B)V");
    g_hud = env->GetStaticMethodID(g_cls, "onHudVisibilityChanged", "(Z)V");
    env->DeleteLocalRef(cls);
}

void emitLine(const char* s)
{
    JNIEnv* e = nullptr;
    g_vm->AttachCurrentThread(&e, nullptr);
    jstring j = e->NewStringUTF(s);
    e->CallStaticVoidMethod(g_cls, g_line, j);
    e->DeleteLocalRef(j);
}

void emitTexture(int segX, int segY, int w, int h)
{
    JNIEnv* e = nullptr;
    g_vm->AttachCurrentThread(&e, nullptr);
    std::vector<jbyte> px(static_cast<size_t>(w) * h * 4, 7);
    jbyteArray a = e->NewByteArray(static_cast<jsize>(px.size()));
    e->SetByteArrayRegion(a, 0, static_cast<jsize>(px.size()), px.data());
    e->CallStaticVoidMethod(g_cls, g_tex, w, h, segX, segY, 0, 1.5f, 2.5f, 0.25f, 10.f, 20.f, a);
    if (e->ExceptionCheck()) { e->ExceptionDescribe(); e->ExceptionClear(); }
    e->DeleteLocalRef(a);
}

void emitHud(bool v)
{
    JNIEnv* e = nullptr;
    g_vm->AttachCurrentThread(&e, nullptr);
    e->CallStaticVoidMethod(g_cls, g_hud, static_cast<jboolean>(v));
}

extern "C" JNIEXPORT void JNICALL Java_org_openmw_EngineActivity_setCompanionDsMap(JNIEnv*, jclass, jboolean on)
{
    g_dsMap.store(on == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL Java_org_openmw_EngineActivity_sendCompanionCommand(JNIEnv* env, jclass /*cls*/, jstring jcmd)
{
    const char* raw = env->GetStringUTFChars(jcmd, nullptr);
    { std::lock_guard<std::mutex> l(g_cmdMutex); g_cmds.push_back(raw); }
    env->ReleaseStringUTFChars(jcmd, raw);
}

extern "C" JNIEXPORT jstring JNICALL Java_org_openmw_EngineActivity_getCompanionQuickKeys(JNIEnv* env, jclass)
{
    return env->NewStringUTF("1|item|Daedric Dagger|icon.dds");
}

extern "C" JNIEXPORT jintArray JNICALL Java_org_openmw_EngineActivity_drainCompanionHaptics(JNIEnv* env, jclass)
{
    jint v[3] = { 1, 2, 3 };
    jintArray a = env->NewIntArray(3);
    env->SetIntArrayRegion(a, 0, 3, v);
    return a;
}

extern "C" JNIEXPORT void JNICALL Java_org_openmw_EngineActivity_setCompanionGyro(JNIEnv*, jclass, jint mode, jfloat sens, jboolean ix, jboolean iy)
{
    std::fprintf(stderr, "[fake] gyro mode=%d sens=%.2f ix=%d iy=%d\n", mode, sens, ix, iy);
}
