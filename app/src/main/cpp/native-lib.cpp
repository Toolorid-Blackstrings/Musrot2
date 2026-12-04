#include <jni.h>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "node.h"

extern "C" JNIEXPORT void JNICALL
Java_com_blackstrings_nodeserver_NodeService_setEnvVar(
        JNIEnv *env,
        jobject /* this */,
        jstring jKey,
        jstring jValue) {
    const char *key = env->GetStringUTFChars(jKey, nullptr);
    const char *value = env->GetStringUTFChars(jValue, nullptr);
    setenv(key, value, 1);
    env->ReleaseStringUTFChars(jKey, key);
    env->ReleaseStringUTFChars(jValue, value);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_blackstrings_nodeserver_NodeService_startNodeWithArguments(
        JNIEnv *env,
        jobject /* this */,
        jobjectArray arguments) {
    jsize argc = env->GetArrayLength(arguments);
    std::vector<std::string> argStrings;
    size_t totalBytes = 0;

    for (jsize i = 0; i < argc; i++) {
        auto jStr = (jstring) env->GetObjectArrayElement(arguments, i);
        const char *cStr = env->GetStringUTFChars(jStr, nullptr);
        argStrings.emplace_back(cStr);
        totalBytes += strlen(cStr) + 1;
        env->ReleaseStringUTFChars(jStr, cStr);
        env->DeleteLocalRef(jStr);
    }

    char *argsBuffer = (char *) calloc(totalBytes, sizeof(char));
    std::vector<char *> argv(argc);
    char *cursor = argsBuffer;

    for (jsize i = 0; i < argc; i++) {
        size_t len = argStrings[i].size() + 1;
        memcpy(cursor, argStrings[i].c_str(), len);
        argv[i] = cursor;
        cursor += len;
    }

    int result = node::Start(argc, argv.data());
    free(argsBuffer);
    return result;
}
