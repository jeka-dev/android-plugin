#include <jni.h>
#include <string>
#include <android/log.h>

// Called from MainActivity
extern "C" JNIEXPORT jstring JNICALL
Java_com_example_nativeapp_MainActivity_greeting(JNIEnv *env, jobject /* this */, jint value) {
    std::string text = "Hello from C++, " + std::to_string(value) + " squared is " + std::to_string(value * value);
    __android_log_print(ANDROID_LOG_INFO, "Native", "%s", text.c_str());
    return env->NewStringUTF(text.c_str());
}
