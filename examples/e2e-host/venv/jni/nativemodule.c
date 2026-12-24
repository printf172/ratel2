#include "ratel_native.h"

#include <android/log.h>
#include <sys/system_properties.h>
#include <sys/syscall.h>
#include <fcntl.h>
#include <unistd.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RatelNativeModule", __VA_ARGS__)

void ratel_module_init(const ratel_native_api_t *a) {
    LOGI("native module init, api_version=%d", a->api_version);
    // native 侧读 serial：验证 __system_property_get 伪装（Java 侧 SystemProperties 已单独 hook）
    char value[PROP_VALUE_MAX];
    value[0] = '\0';
    int len = __system_property_get("ro.serialno", value);
    LOGI("native serial=%s len=%d", value, len);
    // 验证 native 直调 syscall(openat) 也走路径重定向（/sdcard/ -> 每用户 fake sdcard）
    long fd = syscall(__NR_openat, AT_FDCWD, "/sdcard/ratel-venv-syscall.txt",
                      O_WRONLY | O_CREAT | O_APPEND, 0600);
    LOGI("native syscall openat -> %ld", fd);
    if (fd >= 0) {
        long w = syscall(__NR_write, fd, "N", 1);
        LOGI("native syscall write -> %ld", w);
        syscall(__NR_close, fd);
    }
}
