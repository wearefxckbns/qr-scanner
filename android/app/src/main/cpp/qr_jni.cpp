#include <jni.h>
#include <string>

#include "qr_core.h"

extern "C" JNIEXPORT jstring JNICALL
Java_com_camera_qrcode_QrCoreNative_nativeParse(
    JNIEnv *env,
    jobject /* thiz */,
    jstring input) {
    if (input == nullptr) {
        return env->NewStringUTF("{\"type\":\"text\",\"raw\":\"\",\"fields\":{}}");
    }
    const char *chars = env->GetStringUTFChars(input, nullptr);
    char *parsed = qr_parse_payload(chars);
    env->ReleaseStringUTFChars(input, chars);
    if (parsed == nullptr) {
        return env->NewStringUTF("{\"type\":\"text\",\"raw\":\"\",\"fields\":{}}");
    }
    jstring result = env->NewStringUTF(parsed);
    qr_free_string(parsed);
    return result;
}
