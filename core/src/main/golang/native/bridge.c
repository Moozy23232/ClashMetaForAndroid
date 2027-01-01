#include "bridge.h"
#include "trace.h"
#include <string.h>

void (*mark_socket_func)(void *tun_interface, int fd);

int (*query_socket_uid_func)(void *tun_interface, int protocol, const char *source, const char *target);

void (*complete_func)(void *completable, const char *exception);

void (*fetch_report_func)(void *fetch_callback, const char *status_json);

void (*fetch_complete_func)(void *fetch_callback, const char *error);

int (*logcat_received_func)(void *logcat_interface, const char *payload);

int (*open_content_func)(const char *url, char *error, int error_length);

void (*release_object_func)(void *obj);

void mark_socket(void *interface, int fd) {
    TRACE_METHOD();

    mark_socket_func(interface, fd);
}

int query_socket_uid(void *interface, int protocol, char *source, char *target) {
    TRACE_METHOD();

    int result = query_socket_uid_func(interface, protocol, source, target);

    free(source);
    free(target);

    return result;
}

int query_socket_uid_n(void *interface, int protocol, const char *source, int source_len, const char *target, int target_len) {
    TRACE_METHOD();

    if (source_len < 0 || target_len < 0) {
        return -1;
    }

    char src_buf[128];
    char dst_buf[128];
    char *src = src_buf;
    char *dst = dst_buf;
    int src_heap = 0;
    int dst_heap = 0;

    if ((size_t)source_len >= sizeof(src_buf)) {
        src = (char *)malloc((size_t)source_len + 1);
        if (src == NULL) {
            return -1;
        }
        src_heap = 1;
    }
    if ((size_t)target_len >= sizeof(dst_buf)) {
        dst = (char *)malloc((size_t)target_len + 1);
        if (dst == NULL) {
            if (src_heap) {
                free(src);
            }
            return -1;
        }
        dst_heap = 1;
    }

    if (source_len > 0) {
        memcpy(src, source, (size_t)source_len);
    }
    src[source_len] = '\0';

    if (target_len > 0) {
        memcpy(dst, target, (size_t)target_len);
    }
    dst[target_len] = '\0';

    int result = query_socket_uid_func(interface, protocol, src, dst);

    if (src_heap) {
        free(src);
    }
    if (dst_heap) {
        free(dst);
    }

    return result;
}

void complete(void *obj, char *error) {
    TRACE_METHOD();

    complete_func(obj, error);

    free(error);
}

void fetch_complete(void *fetch_callback, char *exception) {
    TRACE_METHOD();

    fetch_complete_func(fetch_callback, exception);

    free(exception);
}

void fetch_report(void *fetch_callback, char *json_status) {
    TRACE_METHOD();

    fetch_report_func(fetch_callback, json_status);

    free(json_status);
}

int logcat_received(void *logcat_interface, char *payload) {
    TRACE_METHOD();

    int result = logcat_received_func(logcat_interface, payload);

    free(payload);

    return result;
}

int open_content(char *url, char *error, int error_length) {
    TRACE_METHOD();

    int result = open_content_func(url, error, error_length);

    free(url);

    return result;
}

void release_object(void *obj) {
    TRACE_METHOD();

    release_object_func(obj);
}

void log_info(char *msg) {
    __android_log_write(ANDROID_LOG_INFO, TAG, msg);

    free(msg);
}

void log_error(char *msg) {
    __android_log_write(ANDROID_LOG_ERROR, TAG, msg);

    free(msg);
}

void log_warn(char *msg) {
    __android_log_write(ANDROID_LOG_WARN, TAG, msg);

    free(msg);
}

void log_debug(char *msg) {
    __android_log_write(ANDROID_LOG_DEBUG, TAG, msg);

    free(msg);
}

void log_verbose(char *msg) {
    __android_log_write(ANDROID_LOG_VERBOSE, TAG, msg);

    free(msg);
}
