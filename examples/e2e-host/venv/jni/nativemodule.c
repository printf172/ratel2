#include "ratel_native.h"

#include <android/log.h>
#include <sys/system_properties.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RatelNativeModule", __VA_ARGS__)

void ratel_module_init(const ratel_native_api_t *a) {
    LOGI("native module init, api_version=%d", a->api_version);
    // native 侧读 serial：验证 __system_property_get 伪装（Java 侧 SystemProperties 已单独 hook）
    char value[PROP_VALUE_MAX];
    value[0] = '\0';
    int len = __system_property_get("ro.serialno", value);
    LOGI("native serial=%s len=%d", value, len);
}
