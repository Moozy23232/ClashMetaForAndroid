#include "jni_helper.h"

#include <malloc.h>
#include <pthread.h>
#include <string.h>

static JavaVM *global_vm;
static pthread_key_t jni_env_key;
static int jni_key_ready;

static jclass c_string;
static jmethodID m_new_string;
static jmethodID m_get_bytes;

static void jni_thread_destructor(void *ptr) {
    if (ptr != NULL && global_vm != NULL) {
        (*global_vm)->DetachCurrentThread(global_vm);
    }
}

void initialize_jni(JavaVM *vm, JNIEnv *env) {
    global_vm = vm;
    if (!jni_key_ready && pthread_key_create(&jni_env_key, jni_thread_destructor) == 0) {
        jni_key_ready = 1;
    }

    c_string = (jclass) new_global(find_class("java/lang/String"));
    m_new_string = find_method(c_string, "<init>", "([B)V");
    m_get_bytes = find_method(c_string, "getBytes", "()[B");
}

JavaVM *global_java_vm() {
    return global_vm;
}

char *jni_get_string(JNIEnv *env, jstring str) {
    jbyteArray array = (*env)->CallObjectMethod(env, str, m_get_bytes);
    int length = (*env)->GetArrayLength(env, array);

    char *content = (char *) malloc(length + 1);

    (*env)->GetByteArrayRegion(env, array, 0, length, (jbyte *) content);
    (*env)->DeleteLocalRef(env, array);

    content[length] = 0;

    return content;
}

jstring jni_new_string(JNIEnv *env, const char *str) {
    if (str == NULL) {
        return NULL;
    }

    size_t length = 0;
    int ascii = 1;
    for (const unsigned char *p = (const unsigned char *) str; *p != 0; p++) {
        if (*p >= 0x80u) {
            ascii = 0;
            length += strlen((const char *) p);
            break;
        }
        length++;
    }
    if (ascii) {
        return (*env)->NewStringUTF(env, str);
    }

    jbyteArray array = (*env)->NewByteArray(env, (jsize) length);

    (*env)->SetByteArrayRegion(env, array, 0, (jsize) length, (const jbyte *) str);

    jstring result = (jstring) (*env)->NewObject(env, c_string, m_new_string, array);
    (*env)->DeleteLocalRef(env, array);

    return result;
}

int jni_catch_exception(JNIEnv *env) {
    int result = (*env)->ExceptionCheck(env);

    if (result) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }

    return result;
}

void jni_attach_thread(struct _scoped_jni *jni) {
    JavaVM *vm = global_java_vm();
    JNIEnv *env = NULL;

    if (jni_key_ready) {
        env = (JNIEnv *) pthread_getspecific(jni_env_key);
    }

    if (env == NULL) {
        if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
            if ((*vm)->AttachCurrentThreadAsDaemon(vm, &env, NULL) != JNI_OK) {
                abort();
            }
            if (jni_key_ready) {
                pthread_setspecific(jni_env_key, env);
            }
        }
    }

    if ((*env)->PushLocalFrame(env, 16) < 0) {
        abort();
    }

    jni->env = env;
    jni->has_frame = 1;
}

void jni_detach_thread(struct _scoped_jni *jni) {
    if (jni->has_frame && jni->env != NULL) {
        (*jni->env)->PopLocalFrame(jni->env, NULL);
        jni->has_frame = 0;
    }
}

void release_string(char **str) {
    free(*str);
}