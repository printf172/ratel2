// 裸 syscall 守护（svc inline 拦截）：捕获内联汇编 svc #0 直接进内核的路径类系统调用。
//
// 背景：libc 函数 hook（Dobby）与 libc syscall() 包装只能覆盖"走 libc 符号"的调用；
// 风控 SDK 用内联汇编 svc #0 直接发系统调用时进程内 inline hook 抓不到。
//
// 方案：扫描 app 自己的 native 库（非系统库、排除 libratel.so）可执行段里的 `svc #0`
// （编码 0xD4000001），改写成本模块专属的 `brk #imm`；命中时进入 SIGTRAP handler：
//   - 从 ucontext 取 syscall 号（x8）与 6 个参数（x0..x5）；
//   - 对路径类 syscall（openat/newfstatat/faccessat/readlinkat/statx/mkdirat/unlinkat/
//     renameat/renameat2/openat2 等）套用与 libc hook 相同的 redirect 规则；
//   - 用 raw svc 转发执行（此时没有 seccomp filter，可在本线程直接做），把返回值写回 x0；
//   - 把 PC 推进到 brk 之后（pc+4），继续执行。
//
// 为什么不用 seccomp（本文件早期实现的教训，记录在 docs）：
//   - SECCOMP_FILTER_FLAG_TSYNC 与 NEW_LISTENER 不能同时用（内核 EINVAL），且每进程只能
//     一个 listener，多线程 app 没法用 USER_NOTIF 覆盖所有线程；
//   - 用 TSYNC+TRAP + 进程内 handler 时，handler 线程也被自己 filter 约束，无法执行被拦
//     的 openat（会再 trap）；转给 fork 的 helper 又会破坏 /proc/self 与 binder/hwbinder
//     等"必须同进程打开"的语义（实测把 >/dev/hwbinder mmap 弄坏）。
//   所以改用 inline svc 改写方案：无需内核特性、无线程/进程语义问题，只对真正走 svc 的
//   调用生效，常规 libc 调用零开销。
//
// 限制：只能拦截已扫描到的 app 自身 native 库里的 svc 指令（系统库如 libc 不发 svc，
// 它们的 libc 函数已经被 Dobby hook 覆盖）；x86_64 暂不支持（ucontext 布局按 arm64）。

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <link.h>
#include <pthread.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/ucontext.h>
#include <unistd.h>

#define SG_TAG "RatelSyscall"
#define SG_LOGI(...) __android_log_print(ANDROID_LOG_INFO, SG_TAG, __VA_ARGS__)
#define SG_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, SG_TAG, __VA_ARGS__)

extern "C" int ratel_redirect_map_nomalloc(const char *path, char *out, size_t out_size);

namespace {

constexpr int SG_MAX_PATH = 512;
constexpr uint32_t SG_SVC0 = 0xD4000001u;            // svc #0
constexpr uint32_t SG_BRK_MAGIC = 0x2A55u;           // brk #0x2A55
constexpr uint32_t SG_BRK_WORD = 0xD4200000u | (SG_BRK_MAGIC << 5);

#if defined(__aarch64__)
static inline long raw_syscall6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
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
#elif defined(__x86_64__)
static inline long raw_syscall6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    long ret;
    register long r10 __asm__("r10") = a3;
    register long r8 __asm__("r8") = a4;
    register long r9 __asm__("r9") = a5;
    __asm__ volatile("syscall"
                     : "=a"(ret)
                     : "a"(nr), "D"(a0), "S"(a1), "d"(a2), "r"(r10), "r"(r8), "r"(r9)
                     : "rcx", "r11", "memory");
    return ret;
}
#else
static inline long raw_syscall6(long, long, long, long, long, long, long) {
    return -ENOSYS;
}
#endif

static bool g_enabled = false;
static volatile long g_patched_svc = 0;
static volatile long g_scanned_libs = 0;
static struct sigaction g_old_sigtrap;

struct scanned_range {
    uintptr_t start;
    size_t size;
};
static scanned_range g_ranges[256];
static int g_range_count = 0;
static pthread_mutex_t g_guard_mutex = PTHREAD_MUTEX_INITIALIZER;

// 已改写的 svc 站点（按地址记录），用于 SIGTRAP handler 被宿主接管时全部还原为 svc。
static uintptr_t g_patched_sites[8192];
static int g_site_count = 0;

static void sigtrap_handler(int, siginfo_t *, void *);

/** 当前生效的 SIGTRAP handler 是否仍是我们安装的；宿主/第三方 SDK 会覆盖该信号。 */
static bool sigtrap_handler_intact() {
    struct sigaction cur;
    memset(&cur, 0, sizeof(cur));
    if (sigaction(SIGTRAP, nullptr, &cur) != 0) {
        return false;
    }
    return (cur.sa_flags & SA_SIGINFO) != 0 && cur.sa_sigaction == sigtrap_handler;
}

static size_t page_size_bytes() {
    size_t page = (size_t) sysconf(_SC_PAGESIZE);
    return page == 0 ? 4096 : page;
}

/** 还原所有已改写的 svc 指令，并永久关闭守护（避免向宿主 SIGTRAP handler 发假信号）。 */
static void disable_guard_restore(const char *reason) {
    if (!g_enabled) return;
    g_enabled = false;
    uintptr_t sites[8192];
    int n = 0;
    pthread_mutex_lock(&g_guard_mutex);
    n = g_site_count;
    for (int i = 0; i < n; i++) sites[i] = g_patched_sites[i];
    g_site_count = 0;
    pthread_mutex_unlock(&g_guard_mutex);
    size_t page = page_size_bytes();
    for (int i = 0; i < n; i++) {
        uintptr_t a = sites[i];
        uintptr_t ps = a & ~(page - 1);
        if (mprotect((void *) ps, page, PROT_READ | PROT_WRITE | PROT_EXEC) == 0) {
            *(volatile uint32_t *) a = SG_SVC0;
            __builtin___clear_cache((char *) ps, (char *) (ps + page));
            mprotect((void *) ps, page, PROT_READ | PROT_EXEC);
        }
    }
    SG_LOGE("svc guard disabled: %s; restored %d svc sites", reason, n);
}

static bool skip_lib(const char *name) {
    if (name == nullptr || name[0] != '/') return true;
    if (strstr(name, "libratel.so") != nullptr) return true;
    static const char *SYSTEM_PREFIXES[] = {
            "/system/", "/apex/", "/vendor/", "/product/", "/odm/",
            "/system_ext/", "/linkerconfig/", "/bionic/",
    };
    for (const char *p : SYSTEM_PREFIXES) {
        if (strncmp(name, p, strlen(p)) == 0) return true;
    }
    return false;
}

static long patch_region(uintptr_t start, size_t size) {
    if (size < 4 || !g_enabled) return 0;
    // 宿主若自己接管 SIGTRAP（如抖音 safemode/npth 的信号栈），BRK 陷阱会被它抢走，
    // 绝不能继续注入：直接拒绝改写，扫描线程随后会还原已改站点并停用守护。
    if (!sigtrap_handler_intact()) return 0;
    pthread_mutex_lock(&g_guard_mutex);
    for (int i = 0; i < g_range_count; i++) {
        if (g_ranges[i].start == start && g_ranges[i].size == size) {
            pthread_mutex_unlock(&g_guard_mutex);
            return 0;
        }
    }
    if (g_range_count < (int) (sizeof(g_ranges) / sizeof(g_ranges[0]))) {
        g_ranges[g_range_count].start = start;
        g_ranges[g_range_count].size = size;
        g_range_count++;
    }
    pthread_mutex_unlock(&g_guard_mutex);

    size_t page = (size_t) sysconf(_SC_PAGESIZE);
    if (page == 0) page = 4096;
    uintptr_t ps = start & ~(page - 1);
    size_t len = ((start + size + page - 1) & ~(page - 1)) - ps;
    if (mprotect((void *) ps, len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        if (mprotect((void *) ps, len, PROT_READ | PROT_WRITE) != 0) {
            return 0;
        }
    }
    uint32_t *w = (uint32_t *) start;
    size_t n = size / 4;
    long patched = 0;
    for (size_t i = 0; i < n; i++) {
        if (w[i] == SG_SVC0) {
            w[i] = SG_BRK_WORD;
            patched++;
            pthread_mutex_lock(&g_guard_mutex);
            if (g_site_count < (int) (sizeof(g_patched_sites) / sizeof(g_patched_sites[0]))) {
                g_patched_sites[g_site_count++] = (uintptr_t) &w[i];
            }
            pthread_mutex_unlock(&g_guard_mutex);
        }
    }
    __builtin___clear_cache((char *) start, (char *) (start + size));
    mprotect((void *) ps, len, PROT_READ | PROT_EXEC);
    if (patched > 0) {
        __atomic_fetch_add(&g_patched_svc, patched, __ATOMIC_RELAXED);
    }
    return patched;
}

static int scan_cb(struct dl_phdr_info *info, size_t, void *) {
    const char *name = info->dlpi_name;
    if (skip_lib(name)) return 0;
    __atomic_fetch_add(&g_scanned_libs, 1, __ATOMIC_RELAXED);
    long lib_patched = 0;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *ph = &info->dlpi_phdr[i];
        if (ph->p_type != PT_LOAD) continue;
        if ((ph->p_flags & PF_X) == 0) continue;
        uintptr_t start = (uintptr_t) info->dlpi_addr + ph->p_vaddr;
        lib_patched += patch_region(start, ph->p_memsz);
    }
    if (lib_patched > 0) {
        SG_LOGI("svc patched: %s (%ld)", name, lib_patched);
    }
    return 0;
}

static void scan_all_libs() {
#if defined(__aarch64__)
    if (!g_enabled || !sigtrap_handler_intact()) return;
    dl_iterate_phdr(scan_cb, nullptr);
#endif
}

// 运行期新加载的 app so（风险 SDK 常在运行时 dlopen/System.load）靠后台扫描 /proc/self/maps
// 捕获：只扫描新出现的 r-x 匿名外的 app 路径，不依赖 dlopen hook（之前用 Dobby hook
// dlopen/android_dlopen_ext 在并发加载时崩过渲染线程，已移除）。
static void scan_proc_maps() {
    FILE *f = fopen("/proc/self/maps", "r");
    if (f == nullptr) return;
    char line[1024];
    while (fgets(line, sizeof(line), f) != nullptr) {
        unsigned long start = 0;
        unsigned long end = 0;
        char perms[8] = {0};
        int pos = 0;
        if (sscanf(line, "%lx-%lx %7s %*s %*s %*s %n", &start, &end, perms, &pos) != 3) {
            continue;
        }
        if (perms[0] != 'r' || perms[2] != 'x') continue;
        char *path = line + pos;
        char *nl = path;
        while (*nl != '\0' && *nl != '\n') nl++;
        *nl = '\0';
        if (path[0] != '/') continue;
        if (skip_lib(path)) continue;
        long n = patch_region((uintptr_t) start, (size_t) (end - start));
        if (n > 0) {
            SG_LOGI("svc patched (maps): %s (%ld)", path, n);
        }
    }
    fclose(f);
}

static void *map_scan_thread(void *) {
    int it = 0;
    for (;;) {
        // 启动后几秒更密地检查，尽快发现宿主接管 SIGTRAP handler 并退出
        usleep((it < 25 ? 200 : 500) * 1000);
        it++;
        if (!g_enabled) break;
        if (!sigtrap_handler_intact()) {
            disable_guard_restore("SIGTRAP handler taken over by app");
            break;
        }
        scan_proc_maps();
    }
    return nullptr;
}

static int copy_cstr(unsigned long long addr, char *out, size_t outsz) {
    if (addr == 0 || outsz == 0) return 0;
    const char *p = (const char *) addr;
    size_t i = 0;
    while (i + 1 < outsz) {
        char c = p[i];
        out[i] = c;
        if (c == '\0') return 1;
        i++;
    }
    out[outsz - 1] = '\0';
    return 1;
}

static void sigtrap_handler(int, siginfo_t *info, void *ctx) {
#if defined(__aarch64__)
    ucontext_t *uc = (ucontext_t *) ctx;
    unsigned long long *r = (unsigned long long *) &uc->uc_mcontext.regs[0];
    uintptr_t pc = (uintptr_t) uc->uc_mcontext.pc;
    if (pc == 0 || *(volatile uint32_t *) pc != SG_BRK_WORD) {
        // 不是我们的 brk：尽量转发旧 handler，否则维持默认（返回）
        if (g_old_sigtrap.sa_flags & SA_SIGINFO) {
            if (g_old_sigtrap.sa_sigaction != nullptr) {
                g_old_sigtrap.sa_sigaction(SIGTRAP, info, ctx);
                return;
            }
        } else if (g_old_sigtrap.sa_handler != nullptr
                && g_old_sigtrap.sa_handler != SIG_DFL
                && g_old_sigtrap.sa_handler != SIG_IGN) {
            g_old_sigtrap.sa_handler(SIGTRAP);
            return;
        }
        return;
    }
    uc->uc_mcontext.pc = pc + 4;
    long nr = (long) r[8];
    long args[6];
    for (int i = 0; i < 6; i++) args[i] = (long) r[i];

    // 路径类 syscall：给绝对路径套 redirect（与 libc hook 同一套规则）
    int p1 = -1;
    int p2 = -1;
#if defined(__NR_openat)
    if (nr == __NR_openat) p1 = 1;
#endif
#if defined(__NR_openat2)
    else if (nr == __NR_openat2) p1 = 1;
#endif
#if defined(__NR_newfstatat)
    else if (nr == __NR_newfstatat) p1 = 1;
#endif
#if defined(__NR_faccessat)
    else if (nr == __NR_faccessat) p1 = 1;
#endif
#if defined(__NR_faccessat2)
    else if (nr == __NR_faccessat2) p1 = 1;
#endif
#if defined(__NR_readlinkat)
    else if (nr == __NR_readlinkat) p1 = 1;
#endif
#if defined(__NR_statx)
    else if (nr == __NR_statx) p1 = 1;
#endif
#if defined(__NR_mkdirat)
    else if (nr == __NR_mkdirat) p1 = 1;
#endif
#if defined(__NR_unlinkat)
    else if (nr == __NR_unlinkat) p1 = 1;
#endif
#if defined(__NR_renameat)
    else if (nr == __NR_renameat) {
        p1 = 1;
        p2 = 3;
    }
#endif
#if defined(__NR_renameat2)
    else if (nr == __NR_renameat2) {
        p1 = 1;
        p2 = 3;
    }
#endif
#if defined(__NR_open)
    else if (nr == __NR_open) p1 = 0;
#endif
#if defined(__NR_stat)
    else if (nr == __NR_stat || nr == __NR_lstat) p1 = 0;
#endif
#if defined(__NR_access)
    else if (nr == __NR_access) p1 = 0;
#endif
#if defined(__NR_readlink)
    else if (nr == __NR_readlink) p1 = 0;
#endif
#if defined(__NR_truncate)
    else if (nr == __NR_truncate) p1 = 0;
#endif
#if defined(__NR_chmod)
    else if (nr == __NR_chmod) p1 = 0;
#endif
#if defined(__NR_fchmodat)
    else if (nr == __NR_fchmodat) p1 = 1;
#endif
#if defined(__NR_symlink)
    else if (nr == __NR_symlink) {
        p1 = 0;
        p2 = 1;
    }
#endif
#if defined(__NR_link)
    else if (nr == __NR_link) {
        p1 = 0;
        p2 = 1;
    }
#endif

    if (p1 >= 0) {
        char in1[SG_MAX_PATH];
        char out1[SG_MAX_PATH];
        if (args[p1] != 0 && copy_cstr((unsigned long long) args[p1], in1, sizeof(in1))) {
            if (in1[0] == '/'
                    && ratel_redirect_map_nomalloc(in1, out1, sizeof(out1))) {
                args[p1] = (long) out1;
            }
        }
        if (p2 >= 0) {
            char in2[SG_MAX_PATH];
            char out2[SG_MAX_PATH];
            if (args[p2] != 0
                    && copy_cstr((unsigned long long) args[p2], in2, sizeof(in2))) {
                if (in2[0] == '/'
                        && ratel_redirect_map_nomalloc(in2, out2, sizeof(out2))) {
                    args[p2] = (long) out2;
                }
            }
        }
    }
    long ret = raw_syscall6(nr, args[0], args[1], args[2], args[3], args[4], args[5]);
    r[0] = (unsigned long long) ret;
#endif
}

}  // namespace

extern "C" int ratel_syscall_guard_enable(void) {
#if !defined(__aarch64__)
    SG_LOGE("syscall guard: only arm64 supported");
    return -1;
#else
    if (g_enabled) return 0;
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = sigtrap_handler;
    sa.sa_flags = SA_SIGINFO | SA_RESTART;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTRAP, &sa, &g_old_sigtrap);
    g_enabled = true;
    scan_all_libs();
    pthread_t th;
    if (pthread_create(&th, nullptr, map_scan_thread, nullptr) == 0) {
        pthread_detach(th);
    }
    SG_LOGI("svc trap guard enabled: scanned_libs=%ld patched_svc=%ld",
            (long) g_scanned_libs, (long) g_patched_svc);
    return 0;
#endif
}

/** dlopen 新库成功后调用（ratel_native.cpp 的 dlopen hook 回调）。 */
extern "C" void ratel_syscall_guard_on_library_loaded(const char *path) {
#if defined(__aarch64__)
    if (!g_enabled || path == nullptr) return;
    scan_all_libs();
#else
    (void) path;
#endif
}
