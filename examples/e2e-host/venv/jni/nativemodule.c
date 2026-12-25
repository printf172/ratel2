#include "ratel_native.h"

#include <android/log.h>
#include <sys/system_properties.h>
#include <sys/syscall.h>
#include <fcntl.h>
#include <unistd.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RatelNativeModule", __VA_ARGS__)
#if defined(__aarch64__)
static inline long raw_svc6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    register long x4 __asm__("x4") = a4;
    register long x5 __asm__("x5") = a5;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
                     : "memory");
    return x0;
}
#endif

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
#if defined(__aarch64__)
    {
    }
    // 内联 svc（绕过 libc 符号与 syscall() 包装）：验证 svc trap 守护的重定向
    const char *rawpath = "/sdcard/ratel-venv-rawsvc.txt";
    long rfd = raw_svc6(__NR_openat, AT_FDCWD, (long) rawpath,
                        O_WRONLY | O_CREAT | O_APPEND, 0600, 0, 0);
    LOGI("rawsvc openat -> %ld", rfd);
    if (rfd >= 0) {
        long w = raw_svc6(__NR_write, rfd, (long) "R", 1, 0, 0, 0);
        LOGI("rawsvc write -> %ld", w);
        raw_svc6(__NR_close, rfd, 0, 0, 0, 0, 0);
    }
#endif
}
