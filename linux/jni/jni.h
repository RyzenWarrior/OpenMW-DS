// OpenMW-DS for Linux: a stand-in for Android's <jni.h>.
//
// androidmain.cpp (the engine side of the companion) is written against JNI: the Kotlin app
// calls its Java_* functions, and it calls back into Kotlin through JNIEnv. On Linux there
// is no Java. This header lets that file compile UNCHANGED: the types are plain C++ objects,
// and every JNIEnv/JavaVM method it uses is implemented in linux/src/companion_linux.cpp,
// which turns "Java" callbacks into messages to the bottom-screen program and turns that
// program's messages into calls of the Java_* functions.
//
// Only the slice of JNI that androidmain.cpp uses is here. If a future version uses more,
// the build fails with a clear "no member named X in _JNIEnv" error: add it here and in
// companion_linux.cpp.
#pragma once

#include <cstdarg>
#include <cstdint>
#include <string>
#include <vector>

#define JNIEXPORT __attribute__((visibility("default")))
#define JNICALL
#define JNI_FALSE 0
#define JNI_TRUE 1
#define JNI_OK 0
#define JNI_ERR (-1)
#define JNI_VERSION_1_6 0x00010006

typedef uint8_t jboolean;
typedef int8_t jbyte;
typedef uint16_t jchar;
typedef int16_t jshort;
typedef int32_t jint;
typedef int64_t jlong;
typedef float jfloat;
typedef double jdouble;
typedef jint jsize;

// Objects. A jstring owns its UTF-8 text; arrays own their elements. Local refs are freed by
// DeleteLocalRef (or by companion_linux.cpp once a call returns). Global refs never are.
struct _jobject
{
    virtual ~_jobject() = default;
};
struct _jclass : _jobject
{
    std::string name;
};
struct _jstring : _jobject
{
    std::string utf8;
};
struct _jarray : _jobject
{
};
struct _jbyteArray : _jarray
{
    std::vector<jbyte> data;
};
struct _jintArray : _jarray
{
    std::vector<jint> data;
};
struct _jfloatArray : _jarray
{
    std::vector<jfloat> data;
};

typedef _jobject* jobject;
typedef _jclass* jclass;
typedef _jstring* jstring;
typedef _jarray* jarray;
typedef _jbyteArray* jbyteArray;
typedef _jintArray* jintArray;
typedef _jfloatArray* jfloatArray;

struct _jmethodID
{
    std::string name;      // e.g. "onCompanionLine"
    std::string signature; // JNI signature, e.g. "(Ljava/lang/String;)V"
};
typedef _jmethodID* jmethodID;

struct _JavaVM;
typedef _JavaVM JavaVM;

struct _JNIEnv
{
    jint GetJavaVM(JavaVM** vm);

    jclass FindClass(const char* name);
    jobject NewGlobalRef(jobject obj);
    void DeleteGlobalRef(jobject obj);
    void DeleteLocalRef(jobject obj);
    jmethodID GetStaticMethodID(jclass cls, const char* name, const char* sig);
    void CallStaticVoidMethod(jclass cls, jmethodID method, ...);

    jstring NewStringUTF(const char* utf8);
    const char* GetStringUTFChars(jstring str, jboolean* isCopy);
    void ReleaseStringUTFChars(jstring str, const char* chars);
    jsize GetStringUTFLength(jstring str);

    jbyteArray NewByteArray(jsize length);
    void SetByteArrayRegion(jbyteArray array, jsize start, jsize length, const jbyte* buf);
    jintArray NewIntArray(jsize length);
    void SetIntArrayRegion(jintArray array, jsize start, jsize length, const jint* buf);
    jfloatArray NewFloatArray(jsize length);
    void SetFloatArrayRegion(jfloatArray array, jsize start, jsize length, const jfloat* buf);
    jsize GetArrayLength(jarray array);

    jboolean ExceptionCheck();
    void ExceptionClear();
    void ExceptionDescribe();
};
typedef _JNIEnv JNIEnv;

struct _JavaVM
{
    jint AttachCurrentThread(JNIEnv** env, void* args);
    jint DetachCurrentThread();
    jint GetEnv(void** env, jint version);
};
