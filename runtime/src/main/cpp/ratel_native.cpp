// ratel native API：模块原生入口可用的 inline hook / 符号解析 / so 加载监听。
// libart 符号解析与 Dobby inline hook 基建复用（LSPlant 同源），此处仅做能力导出。
#include <jni.h>
#include <dobby.h>
#include <android/log.h>

#include <dlfcn.h>
#include <dirent.h>
#include <atomic>
#include <fcntl.h>
#include <link.h>
#include <stdarg.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <spawn.h>
#include <utility>

#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RatelNative", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "RatelNative", __VA_ARGS__)

#define RATEL_NATIVE_API_VERSION 1

// ---- so 加载监听注册表 ----

struct LibWatch {
    std::string name;
    void (*cb)(const char *path, void *handle);
};

static std::vector<LibWatch> g_watches;
static std::mutex g_watch_mutex;
static bool g_linker_hooked = false;

/** dl_iterate_phdr 按短名查已加载库（basename contains 语义）。 */
static void *find_loaded(const char *name_part, std::string *path_out) {
    struct Ctx {
        const char *q;
        void *base;
        std::string path;
        bool found;
    } ctx{name_part, nullptr, {}, false};
    dl_iterate_phdr([](struct dl_phdr_info *info, size_t, void *data) -> int {
        auto *c = (Ctx *) data;
        const char *name = info->dlpi_name ? info->dlpi_name : "";
        const char *slash = strrchr(name, '/');
        const char *bn = slash ? slash + 1 : name;
        if (strstr(bn, c->q) != nullptr) {
            c->base = (void *) info->dlpi_addr;
            c->path = name;
            c->found = true;
            return 1;
        }
        return 0;
    }, &ctx);
    if (ctx.found && path_out) *path_out = ctx.path;
    return ctx.base;
}

/** dlopen/android_dlopen_ext 返回后按 basename 命中回调（一次性，命中即注销）。 */
static void fire_watchers(const char *path, void *handle) {
    const char *slash = strrchr(path, '/');
    const char *bn = slash ? slash + 1 : path;
    std::unique_lock<std::mutex> lk(g_watch_mutex);
    for (auto it = g_watches.begin(); it != g_watches.end();) {
        if (strstr(bn, it->name.c_str()) != nullptr) {
            auto cb = it->cb;
            it = g_watches.erase(it);
            lk.unlock();
            cb(path, handle);
            lk.lock();
        } else {
            ++it;
        }
    }
}

// ---- dlopen / android_dlopen_ext inline hook（所有顶层加载走 libdl stub，可全量拦截） ----

extern "C" void ratel_syscall_guard_on_library_loaded(const char *path);

static void *(*orig_dlopen)(const char *filename, int flag);

static void *my_dlopen(const char *filename, int flag) {
    void *h = orig_dlopen(filename, flag);
    if (h != nullptr && filename != nullptr) {
        fire_watchers(filename, h);
        ratel_syscall_guard_on_library_loaded(filename);
    }
    return h;
}

static void *(*orig_android_dlopen_ext)(const char *filename, int flag, const void *extinfo);

static void *my_android_dlopen_ext(const char *filename, int flag, const void *extinfo) {
    void *h = orig_android_dlopen_ext(filename, flag, extinfo);
    if (h != nullptr && filename != nullptr) {
        fire_watchers(filename, h);
        ratel_syscall_guard_on_library_loaded(filename);
    }
    return h;
}

static void ensure_linker_hooked() {
    if (g_linker_hooked) return;
    g_linker_hooked = true;
    void *addr = dlsym(RTLD_DEFAULT, "dlopen");
    if (addr != nullptr) {
        DobbyHook(addr, (dobby_dummy_func_t) my_dlopen, (dobby_dummy_func_t *) &orig_dlopen);
    }
    addr = dlsym(RTLD_DEFAULT, "android_dlopen_ext");
    if (addr != nullptr) {
        DobbyHook(addr, (dobby_dummy_func_t) my_android_dlopen_ext,
                  (dobby_dummy_func_t *) &orig_android_dlopen_ext);
    }
    LOGI("dlopen/android_dlopen_ext hooked for library watching");
}

// ---- 模块原生 API（函数指针表经 ratel_module_init 传入，零动态链接依赖） ----

extern "C" {

__attribute__((visibility("default")))
int ratel_api_version() { return RATEL_NATIVE_API_VERSION; }

/** inline hook 自验证目标（模块可 hook 它证明链路）。 */
__attribute__((visibility("default")))
int ratel_test_target() { return 1; }

/** inline hook：返回 trampoline（调用即原函数），失败返回 nullptr。 */
__attribute__((visibility("default")))
void *ratel_hook(void *target, void *replacement) {
    dobby_dummy_func_t orig = nullptr;
    if (DobbyHook(target, (dobby_dummy_func_t) replacement, &orig) != 0) {
        return nullptr;
    }
    return (void *) orig;
}

__attribute__((visibility("default")))
int ratel_unhook(void *target) { return DobbyDestroy(target); }

/**
 * 符号解析：lib_name 传 so 短名（libfoo.so）或全路径或 nullptr（RTLD_DEFAULT）。
 * 命中已加载库的 dynsym（系统 so 剥离的内部符号需自行文件 symtab 解析的场景，
 * LSPlant 已内建，此处面向模块的通用符号走标准 dlsym）。
 */
__attribute__((visibility("default")))
void *ratel_resolve(const char *lib_name, const char *symbol) {
    if (lib_name == nullptr) {
        return dlsym(RTLD_DEFAULT, symbol);
    }
    void *h = dlopen(lib_name, RTLD_LAZY | RTLD_NOLOAD);
    if (h == nullptr) {
        std::string path;
        if (find_loaded(lib_name, &path)) {
            h = dlopen(path.c_str(), RTLD_LAZY | RTLD_NOLOAD);
        }
    }
    if (h == nullptr) {
        return nullptr;
    }
    return dlsym(h, symbol);
}

/** so 加载监听：已加载立即回调返回 1；否则注册待加载时回调返回 0。 */
__attribute__((visibility("default")))
int ratel_watch_library(const char *name, void (*on_loaded)(const char *path, void *handle)) {
    std::string path;
    if (find_loaded(name, &path)) {
        void *h = dlopen(path.c_str(), RTLD_LAZY | RTLD_NOLOAD);
        on_loaded(path.c_str(), h);
        return 1;
    }
    {
        std::lock_guard<std::mutex> lk(g_watch_mutex);
        g_watches.push_back({name, on_loaded});
    }
    ensure_linker_hooked();
    return 0;
}


// ---- 路径重定向（1.x IORelocator 精神续作） ----
// 两类规则：
//   文件级（精确匹配）——crcBypass：base.apk → 原始 apk（自校验读到原始字节）
//   目录级（前缀匹配）——一机多号：/data/user/0/<pkg>/ → 每用户数据目录
// 白名单前缀内不重定向（runtime 自身目录 / lib 等）。
// 重定向在 libc 层完成（open/openat/stat/access/mkdir/unlink/rename/opendir …）：
// Java 侧看到的路径不变，实际落盘到每用户目录。
// 关键坑（1.x AssertFixer 修复）：重定向后 AssetManager 若沿用旧 zip 索引
// （patched apk 的 central directory）配新内容体（origin），索引与内容错位 →
// resource api 读 axml 直接 crash。Java 侧 ResourcesRebuilder 必须紧随重定向执行。

struct PathRule {
    std::string from;
    std::string to;
    bool prefix;
};

static std::vector<PathRule> g_redirects;
static std::vector<std::string> g_whitelist;
static std::vector<void *> g_hooked_addrs;
static std::mutex g_redirect_mutex;

// 重定向豁免：runtime 自身读 patched apk（ZipFile 构造瞬间 suspend，fd 打开后 resume）
// thread_local：只影响发起线程，避免多线程时把别的线程的 open 一并放过。
static thread_local bool t_redirect_suspended = false;

static void normalize_dir(std::string *p) {
    if (!p->empty() && p->back() != '/') p->push_back('/');
}

static bool is_whitelisted(const std::string &p) {
    for (const auto &w : g_whitelist) {
        size_t n = (!w.empty() && w.back() == '/') ? w.size() - 1 : w.size();
        if (p.size() >= n && p.compare(0, n, w, 0, n) == 0
                && (p.size() == n || p[n] == '/')) {
            return true;
        }
    }
    return false;
}

/** 命中重定向规则则写入 out 并返回 true。 */
static bool redirect_path(const char *path, std::string *out) {
    if (path == nullptr || t_redirect_suspended) return false;
    std::string p(path);
    std::lock_guard<std::mutex> lk(g_redirect_mutex);
    if (is_whitelisted(p)) return false;
    for (const auto &r : g_redirects) {
        if (r.prefix) {
            if (p.size() >= r.from.size() && p.compare(0, r.from.size(), r.from) == 0) {
                *out = r.to + p.substr(r.from.size());
                return true;
            }
        } else if (p == r.from) {
            *out = r.to;
            return true;
        }
    }
    return false;
}

/** 包装函数用：命中则返回映射后路径（存于 buf），否则原 path。 */
static const char *mapped(const char *path, std::string *buf) {
    std::string out;
    if (redirect_path(path, &out)) {
        *buf = out;
        return buf->c_str();
    }
    return path;
}

// ---- libc 文件 API hook ----

static bool hook_symbol(const char *name, void *replacement, void **orig) {
    void *addr = dlsym(RTLD_DEFAULT, name);
    if (addr == nullptr) return false;
    for (void *a : g_hooked_addrs) {
        // 别名（stat/stat64 等）同一地址只 hook 一次，重复 hook 会破坏 trampoline
        if (a == addr) return false;
    }
    if (DobbyHook(addr, (dobby_dummy_func_t) replacement, (dobby_dummy_func_t *) orig) != 0) {
        LOGE("hook %s failed", name);
        return false;
    }
    g_hooked_addrs.push_back(addr);
    return true;
}

static mode_t take_mode(int flags, va_list ap) {
    if (flags & (O_CREAT | O_TMPFILE)) {
        return static_cast<mode_t>(va_arg(ap, int));
    }
    return 0;
}

// ---- 文件 mtime 伪装（TimeFake：apk/lib 安装时间抖动） ----
static std::unordered_map<std::string, long long> g_fake_mtimes;
static std::mutex g_fake_mtime_mutex;

static void apply_fake_mtime_ts(const char *path, struct timespec *ts) {
    if (path == nullptr || ts == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lk(g_fake_mtime_mutex);
    auto it = g_fake_mtimes.find(path);
    if (it != g_fake_mtimes.end()) {
        ts->tv_sec = it->second;
        ts->tv_nsec = 0;
    }
}

static int (*orig_open)(const char *, int, ...);
static int my_open(const char *path, int flags, ...) {
    std::string mb;
    const char *p = mapped(path, &mb);
    va_list ap;
    va_start(ap, flags);
    mode_t mode = take_mode(flags, ap);
    va_end(ap);
    return orig_open(p, flags, mode);
}

static int (*orig_openat)(int, const char *, int, ...);
static int my_openat(int dirfd, const char *path, int flags, ...) {
    std::string mb;
    const char *p = mapped(path, &mb);
    va_list ap;
    va_start(ap, flags);
    mode_t mode = take_mode(flags, ap);
    va_end(ap);
    return orig_openat(dirfd, p, flags, mode);
}

static int (*orig_open_2)(const char *, int);
static int my_open_2(const char *path, int flags) {
    std::string mb;
    return orig_open_2(mapped(path, &mb), flags);
}

static int (*orig_openat_2)(int, const char *, int);
static int my_openat_2(int dirfd, const char *path, int flags) {
    std::string mb;
    return orig_openat_2(dirfd, mapped(path, &mb), flags);
}

static int (*orig_stat)(const char *, struct stat *);
static int my_stat(const char *path, struct stat *st) {
    std::string mb;
    int r = orig_stat(mapped(path, &mb), st);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_lstat)(const char *, struct stat *);
static int my_lstat(const char *path, struct stat *st) {
    std::string mb;
    int r = orig_lstat(mapped(path, &mb), st);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_fstatat)(int, const char *, struct stat *, int);
static int my_fstatat(int dirfd, const char *path, struct stat *st, int flags) {
    std::string mb;
    int r = orig_fstatat(dirfd, mapped(path, &mb), st, flags);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_stat64)(const char *, struct stat64 *);
static int my_stat64(const char *path, struct stat64 *st) {
    std::string mb;
    int r = orig_stat64(mapped(path, &mb), st);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_lstat64)(const char *, struct stat64 *);
static int my_lstat64(const char *path, struct stat64 *st) {
    std::string mb;
    int r = orig_lstat64(mapped(path, &mb), st);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_fstatat64)(int, const char *, struct stat64 *, int);
static int my_fstatat64(int dirfd, const char *path, struct stat64 *st, int flags) {
    std::string mb;
    int r = orig_fstatat64(dirfd, mapped(path, &mb), st, flags);
    if (r == 0) apply_fake_mtime_ts(path, &st->st_mtim);
    return r;
}

static int (*orig_access)(const char *, int);
static int my_access(const char *path, int mode) {
    std::string mb;
    return orig_access(mapped(path, &mb), mode);
}

static int (*orig_faccessat)(int, const char *, int, int);
static int my_faccessat(int dirfd, const char *path, int mode, int flags) {
    std::string mb;
    return orig_faccessat(dirfd, mapped(path, &mb), mode, flags);
}

static int (*orig_mkdir)(const char *, mode_t);
static int my_mkdir(const char *path, mode_t mode) {
    std::string mb;
    return orig_mkdir(mapped(path, &mb), mode);
}

static int (*orig_mkdirat)(int, const char *, mode_t);
static int my_mkdirat(int dirfd, const char *path, mode_t mode) {
    std::string mb;
    return orig_mkdirat(dirfd, mapped(path, &mb), mode);
}

static int (*orig_rmdir)(const char *);
static int my_rmdir(const char *path) {
    std::string mb;
    return orig_rmdir(mapped(path, &mb));
}

static int (*orig_unlink)(const char *);
static int my_unlink(const char *path) {
    std::string mb;
    return orig_unlink(mapped(path, &mb));
}

static int (*orig_unlinkat)(int, const char *, int);
static int my_unlinkat(int dirfd, const char *path, int flags) {
    std::string mb;
    return orig_unlinkat(dirfd, mapped(path, &mb), flags);
}

static int (*orig_remove)(const char *);
static int my_remove(const char *path) {
    std::string mb;
    return orig_remove(mapped(path, &mb));
}

static int (*orig_rename)(const char *, const char *);
static int my_rename(const char *old_path, const char *new_path) {
    std::string a, b;
    return orig_rename(mapped(old_path, &a), mapped(new_path, &b));
}

static int (*orig_renameat)(int, const char *, int, const char *);
static int my_renameat(int old_dirfd, const char *old_path, int new_dirfd, const char *new_path) {
    std::string a, b;
    return orig_renameat(old_dirfd, mapped(old_path, &a), new_dirfd, mapped(new_path, &b));
}

static int (*orig_renameat2)(int, const char *, int, const char *, unsigned int);
static int my_renameat2(int old_dirfd, const char *old_path, int new_dirfd,
                        const char *new_path, unsigned int flags) {
    std::string a, b;
    return orig_renameat2(old_dirfd, mapped(old_path, &a), new_dirfd, mapped(new_path, &b), flags);
}

static int (*orig_chmod)(const char *, mode_t);
static int my_chmod(const char *path, mode_t mode) {
    std::string mb;
    return orig_chmod(mapped(path, &mb), mode);
}

static int (*orig_fchmodat)(int, const char *, mode_t, int);
static int my_fchmodat(int dirfd, const char *path, mode_t mode, int flags) {
    std::string mb;
    return orig_fchmodat(dirfd, mapped(path, &mb), mode, flags);
}

static int (*orig_chown)(const char *, uid_t, gid_t);
static int my_chown(const char *path, uid_t owner, gid_t group) {
    std::string mb;
    return orig_chown(mapped(path, &mb), owner, group);
}

static int (*orig_lchown)(const char *, uid_t, gid_t);
static int my_lchown(const char *path, uid_t owner, gid_t group) {
    std::string mb;
    return orig_lchown(mapped(path, &mb), owner, group);
}

static ssize_t (*orig_readlink)(const char *, char *, size_t);
static ssize_t my_readlink(const char *path, char *buf, size_t size) {
    std::string mb;
    return orig_readlink(mapped(path, &mb), buf, size);
}

static ssize_t (*orig_readlinkat)(int, const char *, char *, size_t);
static ssize_t my_readlinkat(int dirfd, const char *path, char *buf, size_t size) {
    std::string mb;
    return orig_readlinkat(dirfd, mapped(path, &mb), buf, size);
}

static int (*orig_truncate)(const char *, off64_t);
static int my_truncate(const char *path, off64_t length) {
    std::string mb;
    return orig_truncate(mapped(path, &mb), length);
}

static DIR *(*orig_opendir)(const char *);
static DIR *my_opendir(const char *path) {
    std::string mb;
    return orig_opendir(mapped(path, &mb));
}

static int (*orig_statfs)(const char *, struct statfs *);
static int my_statfs(const char *path, struct statfs *buf) {
    std::string mb;
    return orig_statfs(mapped(path, &mb), buf);
}

static int (*orig_statvfs)(const char *, struct statvfs *);
static int my_statvfs(const char *path, struct statvfs *buf) {
    std::string mb;
    return orig_statvfs(mapped(path, &mb), buf);
}

static int (*orig_symlink)(const char *, const char *);
static int my_symlink(const char *old_path, const char *new_path) {
    std::string a, b;
    return orig_symlink(mapped(old_path, &a), mapped(new_path, &b));
}

static int (*orig_link)(const char *, const char *);
static int my_link(const char *old_path, const char *new_path) {
    std::string a, b;
    return orig_link(mapped(old_path, &a), mapped(new_path, &b));
}

// ---- 系统属性伪装（envmock native 侧：__system_property_get） ----
// Java 侧 SystemProperties.get 已 hook；native 代码读 ro.serialno 等走这里。

static std::unordered_map<std::string, std::string> g_fake_props;
static std::mutex g_fake_props_mutex;
static int (*orig_system_property_get)(const char *, char *);
static bool g_prop_hooked = false;

static int my_system_property_get(const char *name, char *value) {
    if (name != nullptr) {
        std::lock_guard<std::mutex> lk(g_fake_props_mutex);
        auto it = g_fake_props.find(name);
        if (it != g_fake_props.end()) {
            const std::string &v = it->second;
            if (value != nullptr) {
                // PROP_VALUE_MAX = 92（含结尾 0）
                size_t n = v.size() < 91 ? v.size() : 91;
                memcpy(value, v.c_str(), n + 1);
            }
            return (int) v.size();
        }
    }
    return orig_system_property_get(name, value);
}

__attribute__((visibility("default")))
int ratel_set_fake_property(const char *name, const char *value) {
    if (name == nullptr) {
        return -1;
    }
    {
        std::lock_guard<std::mutex> lk(g_fake_props_mutex);
        if (value == nullptr) {
            g_fake_props.erase(name);
        } else {
            g_fake_props[name] = value;
        }
    }
    if (!g_prop_hooked) {
        void *addr = dlsym(RTLD_DEFAULT, "__system_property_get");
        if (addr != nullptr) {
            if (DobbyHook(addr, (dobby_dummy_func_t) my_system_property_get,
                          (dobby_dummy_func_t *) &orig_system_property_get) == 0) {
                g_prop_hooked = true;
                LOGI("__system_property_get hooked for fake properties");
            }
        }
    }
    return 0;
}

// ---- libc syscall() 包装转发：native 代码用 syscall(SYS_openat, ...) 直调也走路径重定向 ----
// 覆盖：通过 libc syscall() 包装的路径类系统调用。内联汇编 svc 指令不经过 libc 符号，
// 需要 seccomp/内核层拦截（未做，记录在 docs）。
static long (*orig_syscall_fn)(long, ...);

static long my_syscall(long number, ...) {
    va_list ap;
    va_start(ap, number);
    unsigned long a0 = va_arg(ap, unsigned long);
    unsigned long a1 = va_arg(ap, unsigned long);
    unsigned long a2 = va_arg(ap, unsigned long);
    unsigned long a3 = va_arg(ap, unsigned long);
    unsigned long a4 = va_arg(ap, unsigned long);
    unsigned long a5 = va_arg(ap, unsigned long);
    va_end(ap);
    if (!orig_syscall_fn) return -1;
    std::string b0, b1;
    const char *p;
    const char *m;
#ifdef __NR_open
    if (number == __NR_open) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_openat
    if (number == __NR_openat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_stat
    if (number == __NR_stat || number == __NR_lstat) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_newfstatat
    if (number == __NR_newfstatat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_fstatat
    if (number == __NR_fstatat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_statx
    if (number == __NR_statx) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_access
    if (number == __NR_access) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_faccessat
    if (number == __NR_faccessat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_faccessat2
    if (number == __NR_faccessat2) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_readlink
    if (number == __NR_readlink) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_readlinkat
    if (number == __NR_readlinkat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_mkdir
    if (number == __NR_mkdir) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_mkdirat
    if (number == __NR_mkdirat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_rmdir
    if (number == __NR_rmdir) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_unlink
    if (number == __NR_unlink) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_unlinkat
    if (number == __NR_unlinkat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_rename
    if (number == __NR_rename) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
        p = (const char *) a1;
        m = mapped(p, &b1);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
#ifdef __NR_renameat
    if (number == __NR_renameat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
        p = (const char *) a3;
        m = mapped(p, &b1);
        if (m != p) a3 = (unsigned long) m;
    }
#endif
#ifdef __NR_renameat2
    if (number == __NR_renameat2) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
        p = (const char *) a3;
        m = mapped(p, &b1);
        if (m != p) a3 = (unsigned long) m;
    }
#endif
#ifdef __NR_truncate
    if (number == __NR_truncate) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_chmod
    if (number == __NR_chmod) {
        p = (const char *) a0;
        m = mapped(p, &b0);
        if (m != p) a0 = (unsigned long) m;
    }
#endif
#ifdef __NR_fchmodat
    if (number == __NR_fchmodat) {
        p = (const char *) a1;
        m = mapped(p, &b0);
        if (m != p) a1 = (unsigned long) m;
    }
#endif
    return orig_syscall_fn(number, a0, a1, a2, a3, a4, a5);
}

// ---- 子进程 exec 路径翻译（MULTI）----
// 父进程的 libc 路径已被重定向到 users/<user>/data，但子进程（如小红书 daemon 的
// app_process32 + CLASSPATH=.../app_asserts/x.dex）没有我们的 libc hook，拿到的是逻辑路径。
// 在 execve/exec*/posix_spawn* 前把 argv/envp 里的逻辑路径映射成实际用户路径。
static char *ratel_translate_child_arg(const char *s) {
    if (s == nullptr) return nullptr;
    std::string b;
    const char *m = mapped(s, &b);
    if (m == nullptr || strcmp(m, s) == 0) return nullptr;
    return strdup(m);
}

static char *ratel_translate_child_env(const char *s) {
    if (s == nullptr) return nullptr;
    const char *eq = strchr(s, '=');
    if (eq == nullptr) return nullptr;
    std::string val(eq + 1);
    std::string b;
    const char *m = mapped(val.c_str(), &b);
    if (m == nullptr || strcmp(m, val.c_str()) == 0) return nullptr;
    std::string out(std::string(s, eq + 1) + m);
    return strdup(out.c_str());
}

static char **ratel_translate_child_array(char *const arr[], bool env) {
    if (arr == nullptr) return nullptr;
    size_t n = 0;
    while (arr[n] != nullptr) n++;
    char **out = (char **) calloc(n + 1, sizeof(char *));
    if (out == nullptr) return nullptr;
    bool changed = false;
    for (size_t i = 0; i < n; i++) {
        char *t = env ? ratel_translate_child_env(arr[i]) : ratel_translate_child_arg(arr[i]);
        if (t != nullptr) {
            out[i] = t;
            changed = true;
        } else {
            out[i] = strdup(arr[i]);
        }
    }
    out[n] = nullptr;
    if (!changed) {
        for (size_t i = 0; i < n; i++) free(out[i]);
        free(out);
        return nullptr;
    }
    return out;
}

typedef int (*execve_fn_t)(const char *, char *const[], char *const[]);
static execve_fn_t orig_execve_hook = nullptr;
static int my_execve(const char *path, char *const argv[], char *const envp[]) {
    LOGI("RatelExec: execve %s", path ? path : "(null)");
    std::string b;
    const char *mp = mapped(path, &b);
    char **a = ratel_translate_child_array(argv, false);
    char **e = ratel_translate_child_array(envp, true);
    return orig_execve_hook(mp ? mp : path, a ? a : argv, e ? e : envp);
}

typedef int (*execv_fn_t)(const char *, char *const[]);
static execv_fn_t orig_execv_hook = nullptr;
static int my_execv(const char *path, char *const argv[]) {
    LOGI("RatelExec: execv %s", path ? path : "(null)");
    std::string b;
    const char *mp = mapped(path, &b);
    char **a = ratel_translate_child_array(argv, false);
    return orig_execv_hook(mp ? mp : path, a ? a : argv);
}

typedef int (*execvp_fn_t)(const char *, char *const[]);
static execvp_fn_t orig_execvp_hook = nullptr;
static int my_execvp(const char *file, char *const argv[]) {
    LOGI("RatelExec: execvp %s", file ? file : "(null)");
    char **a = ratel_translate_child_array(argv, false);
    return orig_execvp_hook(file, a ? a : argv);
}

typedef int (*execvpe_fn_t)(const char *, char *const[], char *const[]);
static execvpe_fn_t orig_execvpe_hook = nullptr;
static int my_execvpe(const char *file, char *const argv[], char *const envp[]) {
    LOGI("RatelExec: execvpe %s", file ? file : "(null)");
    char **a = ratel_translate_child_array(argv, false);
    char **e = ratel_translate_child_array(envp, true);
    return orig_execvpe_hook(file, a ? a : argv, e ? e : envp);
}

typedef int (*posix_spawn_fn_t)(pid_t *, const char *,
        const posix_spawn_file_actions_t *, const posix_spawnattr_t *,
        char *const[], char *const[]);
static posix_spawn_fn_t orig_posix_spawn_hook = nullptr;
static int my_posix_spawn(pid_t *pid, const char *path,
        const posix_spawn_file_actions_t *fa, const posix_spawnattr_t *attr,
        char *const argv[], char *const envp[]) {
    LOGI("RatelExec: posix_spawn %s", path ? path : "(null)");
    std::string b;
    const char *mp = mapped(path, &b);
    char **a = ratel_translate_child_array(argv, false);
    char **e = ratel_translate_child_array(envp, true);
    return orig_posix_spawn_hook(pid, mp ? mp : path, fa, attr, a ? a : argv, e ? e : envp);
}

static posix_spawn_fn_t orig_posix_spawnp_hook = nullptr;
static int my_posix_spawnp(pid_t *pid, const char *file,
        const posix_spawn_file_actions_t *fa, const posix_spawnattr_t *attr,
        char *const argv[], char *const envp[]) {
    LOGI("RatelExec: posix_spawnp %s", file ? file : "(null)");
    char **a = ratel_translate_child_array(argv, false);
    char **e = ratel_translate_child_array(envp, true);
    return orig_posix_spawnp_hook(pid, file, fa, attr, a ? a : argv, e ? e : envp);
}

// ---- MULTI：给 app_process 子进程准备逻辑路径软链 ----
// 在 app 进程内（正确 uid/SELinux 上下文）创建 /data/data/<pkg>/<name> ->
// users/<user>/data/<name> 的软链；lib 重定向只作用于本进程，子进程需要通过软链看到同一份数据。
// 把目录做成真实目录 + 文件硬链接（保持 /data/user/0/<pkg>/<name>/... 的逻辑路径
// 不发生 symlink 解析，子进程里的路径相关逻辑看到的就是原路径；供 XHS daemon 的
// app_asserts 使用）。
static void ratel_sync_hardlink_dir(const char *actualDir, const char *linkDir) {
    struct stat lst;
    if (lstat(linkDir, &lst) == 0 && S_ISLNK(lst.st_mode)) {
        unlink(linkDir);
    } else if (lstat(linkDir, &lst) == 0 && !S_ISDIR(lst.st_mode)) {
        return;
    }
    mkdir(linkDir, 0700);
    DIR *d = opendir(actualDir);
    if (d == nullptr) return;
    struct dirent *e;
    while ((e = readdir(d)) != nullptr) {
        const char *name = e->d_name;
        if (name[0] == '.' && (name[1] == 0 || (name[1] == '.' && name[2] == 0))) continue;
        std::string src = std::string(actualDir) + "/" + name;
        std::string dst = std::string(linkDir) + "/" + name;
        struct stat st;
        if (lstat(src.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) continue;
        struct stat dstSt;
        if (lstat(dst.c_str(), &dstSt) == 0) {
            if (S_ISREG(dstSt.st_mode) && dstSt.st_ino == st.st_ino) continue;
            unlink(dst.c_str());
        }
        link(src.c_str(), dst.c_str());
    }
    closedir(d);
}

static void ratel_sync_symlinks_in_dir(const char *actualDir, const char *linkDir,
                                       bool skipRatel) {
    DIR *d = opendir(actualDir);
    if (d == nullptr) return;
    struct dirent *e;
    while ((e = readdir(d)) != nullptr) {
        const char *name = e->d_name;
        if (name[0] == '.' && (name[1] == 0 || (name[1] == '.' && name[2] == 0))) continue;
        if (strcmp(name, "files") == 0 || strcmp(name, "lib") == 0) continue;
        if (skipRatel && strcmp(name, "ratel") == 0) continue;
        std::string target = std::string(actualDir) + "/" + name;
        std::string link = std::string(linkDir) + "/" + name;
        struct stat st;
        if (strcmp(name, "app_asserts") == 0) {
            struct stat srcSt;
            if (lstat(target.c_str(), &srcSt) == 0 && S_ISDIR(srcSt.st_mode)) {
                ratel_sync_hardlink_dir(target.c_str(), link.c_str());
                continue;
            }
        }
        if (lstat(link.c_str(), &st) == 0) {
            if (!S_ISLNK(st.st_mode)) continue; // 不覆盖真实文件/目录
            char buf[PATH_MAX];
            ssize_t n = readlink(link.c_str(), buf, sizeof(buf) - 1);
            if (n > 0) {
                buf[n] = 0;
                if (target == buf) continue;
            }
            unlink(link.c_str());
        }
        symlink(target.c_str(), link.c_str());
    }
    closedir(d);
}

static bool ratel_sync_user_symlinks(const char *pkg, const char *dataRoot) {
    if (pkg == nullptr || dataRoot == nullptr) return false;
    bool prev = t_redirect_suspended;
    t_redirect_suspended = true;
    std::string base = std::string("/data/data/") + pkg;
    ratel_sync_symlinks_in_dir(dataRoot, base.c_str(), true);
    std::string filesActual = std::string(dataRoot) + "/files";
    std::string filesLink = base + "/files";
    mkdir(filesLink.c_str(), 0700);
    ratel_sync_symlinks_in_dir(filesActual.c_str(), filesLink.c_str(), true);
    t_redirect_suspended = prev;
    return true;
}

// ---- native 函数级 trace（最多 8 个符号；整数参数/返回值，arm32 4 个参数、其它 8 个） ----
#if defined(__arm__) && !defined(__aarch64__)
#define RATEL_TRACE_ARGS 4
#else
#define RATEL_TRACE_ARGS 8
#endif
typedef uintptr_t (*ratel_trace_fn_t)(
        uintptr_t, uintptr_t, uintptr_t, uintptr_t
#if RATEL_TRACE_ARGS > 4
        , uintptr_t, uintptr_t, uintptr_t, uintptr_t
#endif
);
static ratel_trace_fn_t g_trace_orig[8] = {};
static const char *g_trace_names[8] = {};
static thread_local bool t_in_native_trace = false;
static std::atomic<int> g_trace_next{0};

#define RATEL_TRACE_WRAPPER(N) \
static uintptr_t ratel_trace_wrapper_##N(uintptr_t a0, uintptr_t a1, uintptr_t a2, uintptr_t a3 \
    RATEL_TRACE_EXTRA_ARGS_DECL) { \
    if (t_in_native_trace || g_trace_orig[N] == nullptr) { \
        return g_trace_orig[N](a0, a1, a2, a3 RATEL_TRACE_EXTRA_ARGS); \
    } \
    t_in_native_trace = true; \
    __android_log_print(ANDROID_LOG_INFO, "RatelNativeTrace", \
            "-> [%d] %s args=%lx,%lx,%lx,%lx" RATEL_TRACE_FMT_EXTRA, \
            N, g_trace_names[N] ? g_trace_names[N] : "?", \
            (unsigned long) a0, (unsigned long) a1, (unsigned long) a2, (unsigned long) a3 \
            RATEL_TRACE_LOG_EXTRA); \
    uintptr_t ret = g_trace_orig[N](a0, a1, a2, a3 RATEL_TRACE_EXTRA_ARGS); \
    __android_log_print(ANDROID_LOG_INFO, "RatelNativeTrace", "<- [%d] %s ret=%lx", \
            N, g_trace_names[N] ? g_trace_names[N] : "?", (unsigned long) ret); \
    t_in_native_trace = false; \
    return ret; \
}
#if RATEL_TRACE_ARGS > 4
#define RATEL_TRACE_EXTRA_ARGS_DECL , uintptr_t a4, uintptr_t a5, uintptr_t a6, uintptr_t a7
#define RATEL_TRACE_EXTRA_ARGS , a4, a5, a6, a7
#define RATEL_TRACE_FMT_EXTRA ",%lx,%lx,%lx,%lx"
#define RATEL_TRACE_LOG_EXTRA , (unsigned long) a4, (unsigned long) a5, (unsigned long) a6, (unsigned long) a7
#else
#define RATEL_TRACE_EXTRA_ARGS_DECL
#define RATEL_TRACE_EXTRA_ARGS
#define RATEL_TRACE_FMT_EXTRA
#define RATEL_TRACE_LOG_EXTRA
#endif
RATEL_TRACE_WRAPPER(0)
RATEL_TRACE_WRAPPER(1)
RATEL_TRACE_WRAPPER(2)
RATEL_TRACE_WRAPPER(3)
RATEL_TRACE_WRAPPER(4)
RATEL_TRACE_WRAPPER(5)
RATEL_TRACE_WRAPPER(6)
RATEL_TRACE_WRAPPER(7)

static int ratel_add_native_trace(const char *lib, const char *symbol) {
    if (symbol == nullptr || symbol[0] == 0) return -1;
    int slot = g_trace_next.fetch_add(1);
    if (slot < 0 || slot >= 8) return -1;
    void *addr = ratel_resolve(lib, symbol);
    if (addr == nullptr) return -1;
    dobby_dummy_func_t wrappers[8] = {
        (dobby_dummy_func_t) &ratel_trace_wrapper_0, (dobby_dummy_func_t) &ratel_trace_wrapper_1,
        (dobby_dummy_func_t) &ratel_trace_wrapper_2, (dobby_dummy_func_t) &ratel_trace_wrapper_3,
        (dobby_dummy_func_t) &ratel_trace_wrapper_4, (dobby_dummy_func_t) &ratel_trace_wrapper_5,
        (dobby_dummy_func_t) &ratel_trace_wrapper_6, (dobby_dummy_func_t) &ratel_trace_wrapper_7,
    };
    dobby_dummy_func_t orig = nullptr;
    if (DobbyHook(addr, wrappers[slot], &orig) != 0) {
        return -1;
    }
    g_trace_orig[slot] = (ratel_trace_fn_t) orig;
    std::string name = std::string(lib ? lib : "?") + "!" + symbol;
    char *dup = strdup(name.c_str());
    g_trace_names[slot] = dup;
    return slot;
}

static bool g_fs_hooks_installed = false;

/** 惰性安装 libc 文件 API hook（重定向规则第一次注册时）。 */
static void ensure_fs_hooks() {
    if (g_fs_hooks_installed) return;
    g_fs_hooks_installed = true;
    int n = 0;
    n += hook_symbol("open", (void *) my_open, (void **) &orig_open);
    n += hook_symbol("openat", (void *) my_openat, (void **) &orig_openat);
    n += hook_symbol("__open_2", (void *) my_open_2, (void **) &orig_open_2);
    n += hook_symbol("__openat_2", (void *) my_openat_2, (void **) &orig_openat_2);
    n += hook_symbol("stat", (void *) my_stat, (void **) &orig_stat);
    n += hook_symbol("lstat", (void *) my_lstat, (void **) &orig_lstat);
    n += hook_symbol("fstatat", (void *) my_fstatat, (void **) &orig_fstatat);
    n += hook_symbol("stat64", (void *) my_stat64, (void **) &orig_stat64);
    n += hook_symbol("lstat64", (void *) my_lstat64, (void **) &orig_lstat64);
    n += hook_symbol("fstatat64", (void *) my_fstatat64, (void **) &orig_fstatat64);
    n += hook_symbol("access", (void *) my_access, (void **) &orig_access);
    // ratel 修复 Dobby Thumb b.cond 重定位（基址 0xe000→0xd000）后，arm32 faccessat 可正常 hook；
    // 之前 arm32 跳过 faccessat 的临时规避已移除。
    n += hook_symbol("faccessat", (void *) my_faccessat, (void **) &orig_faccessat);
    n += hook_symbol("mkdir", (void *) my_mkdir, (void **) &orig_mkdir);
    n += hook_symbol("mkdirat", (void *) my_mkdirat, (void **) &orig_mkdirat);
    n += hook_symbol("rmdir", (void *) my_rmdir, (void **) &orig_rmdir);
    n += hook_symbol("unlink", (void *) my_unlink, (void **) &orig_unlink);
    n += hook_symbol("unlinkat", (void *) my_unlinkat, (void **) &orig_unlinkat);
    n += hook_symbol("remove", (void *) my_remove, (void **) &orig_remove);
    n += hook_symbol("syscall", (void *) my_syscall, (void **) &orig_syscall_fn);
    n += hook_symbol("rename", (void *) my_rename, (void **) &orig_rename);
    n += hook_symbol("renameat", (void *) my_renameat, (void **) &orig_renameat);
    n += hook_symbol("renameat2", (void *) my_renameat2, (void **) &orig_renameat2);
    n += hook_symbol("chmod", (void *) my_chmod, (void **) &orig_chmod);
    n += hook_symbol("fchmodat", (void *) my_fchmodat, (void **) &orig_fchmodat);
    n += hook_symbol("chown", (void *) my_chown, (void **) &orig_chown);
    n += hook_symbol("lchown", (void *) my_lchown, (void **) &orig_lchown);
    n += hook_symbol("readlink", (void *) my_readlink, (void **) &orig_readlink);
    n += hook_symbol("readlinkat", (void *) my_readlinkat, (void **) &orig_readlinkat);
    n += hook_symbol("truncate", (void *) my_truncate, (void **) &orig_truncate);
    n += hook_symbol("opendir", (void *) my_opendir, (void **) &orig_opendir);
    n += hook_symbol("statfs", (void *) my_statfs, (void **) &orig_statfs);
    n += hook_symbol("statvfs", (void *) my_statvfs, (void **) &orig_statvfs);
    n += hook_symbol("symlink", (void *) my_symlink, (void **) &orig_symlink);
    n += hook_symbol("link", (void *) my_link, (void **) &orig_link);
    // 子进程 exec 路径翻译（MULTI；XHS daemon 通过 app_process + CLASSPATH 启动）
    n += hook_symbol("execve", (void *) my_execve, (void **) &orig_execve_hook);
    n += hook_symbol("execv", (void *) my_execv, (void **) &orig_execv_hook);
    n += hook_symbol("execvp", (void *) my_execvp, (void **) &orig_execvp_hook);
    n += hook_symbol("execvpe", (void *) my_execvpe, (void **) &orig_execvpe_hook);
    n += hook_symbol("posix_spawn", (void *) my_posix_spawn, (void **) &orig_posix_spawn_hook);
    n += hook_symbol("posix_spawnp", (void *) my_posix_spawnp, (void **) &orig_posix_spawnp_hook);
    LOGI("file redirect hooks installed: %d symbols", n);
}

/**
 * 无堆分配的路径映射（svc trap 守护的 SIGTRAP handler 用；逻辑与 mapped() 一致）。
 * handler 里不能分配堆内存，所以单独提供。
 * 返回 1 = 命中重定向（out 写入新路径）；0 = 不映射。
 */
extern "C" int ratel_redirect_map_nomalloc(const char *path, char *out, size_t out_size) {
    if (path == nullptr || out == nullptr || out_size == 0) return 0;
    std::lock_guard<std::mutex> lk(g_redirect_mutex);
    if (t_redirect_suspended) return 0;
    const size_t plen = strlen(path);
    for (const auto &w : g_whitelist) {
        size_t n = (!w.empty() && w.back() == '/') ? w.size() - 1 : w.size();
        if (plen >= n && strncmp(path, w.c_str(), n) == 0
                && (plen == n || path[n] == '/')) {
            return 0;
        }
    }
    for (const auto &r : g_redirects) {
        const size_t from_len = r.from.size();
        bool hit = r.prefix
                ? (plen >= from_len && strncmp(path, r.from.c_str(), from_len) == 0)
                : (plen == from_len && strncmp(path, r.from.c_str(), from_len) == 0);
        if (!hit) continue;
        const size_t tail = r.prefix ? plen - from_len : 0;
        const size_t need = r.to.size() + tail + 1;
        if (need > out_size) return 0;
        memcpy(out, r.to.c_str(), r.to.size());
        if (tail > 0) memcpy(out + r.to.size(), path + from_len, tail);
        out[r.to.size() + tail] = '\0';
        return 1;
    }
    return 0;
}

/** 重定向豁免开关（runtime 内部读 patched apk 用；ZipFile 构造瞬间挂起）。 */
__attribute__((visibility("default")))
int ratel_redirect_suspend() {
    t_redirect_suspended = true;
    return 0;
}

__attribute__((visibility("default")))
int ratel_redirect_resume() {
    t_redirect_suspended = false;
    return 0;
}

/**
 * 文件级重定向（精确路径匹配）：打开 origPath 时实际打开 newPath。
 * 典型：base.apk → 释放的原始 apk（crc/hash 校验读到原始字节）。
 */
__attribute__((visibility("default")))
int ratel_redirect_file(const char *orig_path, const char *new_path) {
    if (orig_path == nullptr || new_path == nullptr) return -1;
    {
        std::lock_guard<std::mutex> lk(g_redirect_mutex);
        g_redirects.push_back({orig_path, new_path, false});
    }
    ensure_fs_hooks();
    return 0;
}

/**
 * 目录级重定向（前缀匹配）：from 目录（含结尾 '/'）下的访问映射到 to 目录。
 * 典型：一机多号 —— /data/user/0/<pkg>/ → /data/data/<pkg>/files/ratel/users/<uid>/data/
 */
__attribute__((visibility("default")))
int ratel_redirect_dir(const char *from_dir, const char *to_dir) {
    if (from_dir == nullptr || to_dir == nullptr) return -1;
    std::string from(from_dir), to(to_dir);
    normalize_dir(&from);
    normalize_dir(&to);
    {
        std::lock_guard<std::mutex> lk(g_redirect_mutex);
        g_redirects.push_back({from, to, true});
    }
    ensure_fs_hooks();
    return 0;
}

/** 白名单前缀：命中路径不参与重定向（runtime 自身目录 / lib 等）。 */
__attribute__((visibility("default")))
int ratel_whitelist_dir(const char *path) {
    if (path == nullptr) return -1;
    std::string w(path);
    normalize_dir(&w);
    {
        std::lock_guard<std::mutex> lk(g_redirect_mutex);
        g_whitelist.push_back(w);
    }
    return 0;
}

/**
 * 文件 mtime 伪装：stat/lstat/fstatat 命中 path 时返回给定 mtime（TimeFake 用）。
 */
__attribute__((visibility("default")))
int ratel_set_fake_mtime(const char *path, long long mtime) {
    if (path == nullptr) return -1;
    {
        std::lock_guard<std::mutex> lk(g_fake_mtime_mutex);
        g_fake_mtimes[path] = mtime;
    }
    ensure_fs_hooks();
    return 0;
}

} // extern "C"

// 与分发的 ratel_native.h 保持二进制一致（模块按头文件编译）
struct ratel_native_api {
    int api_version;
    void *(*hook)(void *target, void *replacement);
    int (*unhook)(void *target);
    void *(*resolve)(const char *lib_name, const char *symbol);
    int (*watch_library)(const char *name, void (*on_loaded)(const char *path, void *handle));
    int (*redirect_file)(const char *orig_path, const char *new_path);
};

static struct ratel_native_api g_native_api = {
        RATEL_NATIVE_API_VERSION,
        ratel_hook,
        ratel_unhook,
        ratel_resolve,
        ratel_watch_library,
        ratel_redirect_file,
};

// java 桥（RatelJNI 动态注册表引用）：重定向豁免
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeRedirectSuspend(JNIEnv *, jclass) {
    return ratel_redirect_suspend() == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
impl_nativeRedirectResume(JNIEnv *, jclass) {
    return ratel_redirect_resume() == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
impl_nativeAddNativeTrace(JNIEnv *env, jclass, jstring libJ, jstring symJ) {
    const char *lib = libJ ? env->GetStringUTFChars(libJ, nullptr) : nullptr;
    const char *sym = env->GetStringUTFChars(symJ, nullptr);
    int slot = ratel_add_native_trace(lib, sym);
    if (lib) env->ReleaseStringUTFChars(libJ, lib);
    env->ReleaseStringUTFChars(symJ, sym);
    return slot;
}

extern "C" JNIEXPORT jboolean JNICALL
impl_nativeSyncUserSymlinks(JNIEnv *env, jclass, jstring pkgJ, jstring dataRootJ) {
    const char *pkg = env->GetStringUTFChars(pkgJ, nullptr);
    const char *dataRoot = env->GetStringUTFChars(dataRootJ, nullptr);
    bool ok = ratel_sync_user_symlinks(pkg, dataRoot);
    env->ReleaseStringUTFChars(pkgJ, pkg);
    env->ReleaseStringUTFChars(dataRootJ, dataRoot);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：文件重定向
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeRedirectFile(JNIEnv *env, jclass, jstring origPath, jstring newPath) {
    const char *orig = env->GetStringUTFChars(origPath, nullptr);
    const char *dest = env->GetStringUTFChars(newPath, nullptr);
    int rc = ratel_redirect_file(orig, dest);
    env->ReleaseStringUTFChars(origPath, orig);
    env->ReleaseStringUTFChars(newPath, dest);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：目录级重定向（一机多号）
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeRedirectDir(JNIEnv *env, jclass, jstring fromDir, jstring toDir) {
    const char *from = env->GetStringUTFChars(fromDir, nullptr);
    const char *to = env->GetStringUTFChars(toDir, nullptr);
    int rc = ratel_redirect_dir(from, to);
    env->ReleaseStringUTFChars(fromDir, from);
    env->ReleaseStringUTFChars(toDir, to);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：白名单（不参与重定向的路径前缀）
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeWhitelistDir(JNIEnv *env, jclass, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    int rc = ratel_whitelist_dir(p);
    env->ReleaseStringUTFChars(path, p);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：系统属性伪装（__system_property_get）
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeSetFakeProperty(JNIEnv *env, jclass, jstring name, jstring value) {
    const char *n = env->GetStringUTFChars(name, nullptr);
    const char *v = value == nullptr ? nullptr : env->GetStringUTFChars(value, nullptr);
    int rc = ratel_set_fake_property(n, v);
    env->ReleaseStringUTFChars(name, n);
    if (v != nullptr) {
        env->ReleaseStringUTFChars(value, v);
    }
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：文件 mtime 伪装
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeSetFakeMtime(JNIEnv *env, jclass, jstring path, jlong mtime) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    int rc = ratel_set_fake_mtime(p, static_cast<long long>(mtime));
    env->ReleaseStringUTFChars(path, p);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// java 桥（RatelJNI 动态注册表引用）：调用模块 so 的 ratel_module_init 入口
extern "C" JNIEXPORT jboolean JNICALL
impl_nativeModuleInit(JNIEnv *env, jclass, jstring soPath) {
    const char *path = env->GetStringUTFChars(soPath, nullptr);
    void *h = dlopen(path, RTLD_LAZY | RTLD_NOLOAD); // 已由 System.load 加载，仅取 handle
    if (h != nullptr) {
        // 模块 so 是 app 自己的库，装上 svc trap 守护后立即扫描其中内联 svc
        ratel_syscall_guard_on_library_loaded(path);
    }
    env->ReleaseStringUTFChars(soPath, path);
    if (h == nullptr) {
        LOGE("native module: dlopen NOLOAD failed");
        return JNI_FALSE;
    }
    auto init = (void (*)(const struct ratel_native_api *)) dlsym(h, "ratel_module_init");
    if (init == nullptr) {
        LOGE("native module: ratel_module_init not exported");
        return JNI_FALSE;
    }
    init(&g_native_api);
    return JNI_TRUE;
}
