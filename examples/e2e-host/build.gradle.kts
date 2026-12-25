import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer

plugins {
    id("com.android.application")
}

// e2e 最小宿主：assembleRelease 产 origin apk；e2e 任务跑全链
// （init 模板模块 → ratelBuild → adb install → logcat 断言）

android {
    namespace = "com.ratel.e2ehost"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ratel.e2ehost"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

val adbPath: String = run {
    val home = System.getenv("ANDROID_HOME")
        ?: File(System.getProperty("user.home"), "Library/Android/sdk").absolutePath
    File(home, "platform-tools/adb").absolutePath
}

val ratelBinPath: String = rootProject.layout.buildDirectory
    .file("install-ratel/bin/ratel").get().asFile.absolutePath

/** origin apk 的 entry 指纹（name+crc+size），与 e2e-host logSelfCrc 同算法。 */
fun originCrc(origin: File): Long {
    val crc = CRC32()
    ZipFile(origin).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            crc.update(e.name.toByteArray(Charsets.UTF_8))
            crc.update(e.crc.toInt())
            crc.update(e.size.toInt())
        }
    }
    return crc.value
}

fun runCmd(vararg cmd: String, dir: File? = null, capture: Boolean = false): String {
    val pb = ProcessBuilder(*cmd)
    if (dir != null) pb.directory(dir)
    pb.redirectErrorStream(true)
    val p = pb.start()
    val output = p.inputStream.bufferedReader().readText()
    if (!capture && output.isNotBlank()) print(output)
    check(p.waitFor(10, TimeUnit.MINUTES) && p.exitValue() == 0) {
        "命令失败: ${cmd.joinToString(" ")}\n$output"
    }
    return output
}

/** 安装 APK：先 adb install；MIUI 等拦截 USB 安装时回退到 root（su -c pm install）。 */
fun installApk(serial: String, apk: File, pkg: String = "") {
    try {
        runCmd(adbPath, "-s", serial, "install", apk.absolutePath, capture = true)
        return
    } catch (e: Exception) {
        println("[install] adb install 失败，回退 root 安装: ${e.message?.lineSequence()?.first()}")
    }
    val remote = "/data/local/tmp/ratel-install-${System.currentTimeMillis()}.apk"
    runCmd(adbPath, "-s", serial, "push", apk.absolutePath, remote, capture = true)
    if (pkg.isNotEmpty()) {
        try {
            runCmd(adbPath, "-s", serial, "shell", "su -c 'pm uninstall $pkg'", capture = true)
        } catch (e: Exception) {
        }
    }
    runCmd(adbPath, "-s", serial, "shell", "su -c 'pm install -r $remote'", capture = true)
}

/**
 * 全链 e2e：构建 e2e-host → init（默认模板模块）→ gradle ratelBuild → 安装 → logcat 断言。
 * 断言集（覆盖核心链路）：
 *   1. "ratel bootstrap done"      入口注入 + runtime 生效
 *   2. "lsplant init ok"           hook 运行时（libart 符号解析）
 *   3. "module entry ok"           模块加载（plugin-base 全链）
 *   4. "onResume -> "              LSPlant hook 真实触发
 * 设备：ANDROID_SERIAL 或第一台在线设备；无设备跳过（exit 0）。
 */
tasks.register("e2e") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e] 无已连接设备，跳过（CI 接模拟器后自动覆盖）")
            return@doLast
        }
        println("[e2e] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-ws")
        ws.deleteRecursively()

        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)

        // crcBypass 场景：yaml 开启（注入完整 origin.apk + fd 重定向）
        val yaml = File(ws, "project.yaml")
        yaml.writeText(yaml.readText().replace("crcBypass: false", "crcBypass: true"))

        // origin 期望 crc（与 e2e-host MainActivity.logSelfCrc 同算法：entry name+crc+size）
        val expected = originCrc(origin)
        println("[e2e] origin-crc=$expected")

        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()

        // workspace 每次重建生成新开发证书——先卸载旧签名版本保证幂等（允许失败：可能未装/PM 未就绪）
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e] uninstall 跳过: ${e.message?.lineSequence()?.first()}")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n", "com.ratel.e2ehost/.MainActivity")
        Thread.sleep(9000)
        val logs = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)

        val asserts = listOf(
            "ratel bootstrap done",
            "lsplant init ok",
            "module entry ok",
            "onResume -> ",
            "crcBypass: redirect",        // 重定向已安装
            "resources rebuilt",          // Resources 重建（zip 索引一致性）
            "self-crc=$expected",         // 自校验读到原始字节
            "axml-read=OK",                // 资源系统读 axml 无 crash（索引一致性）
        )
        var failed = false
        for (a in asserts) {
            val hit = logs.contains(a)
            println("[e2e] ${if (hit) "PASS" else "FAIL"} $a")
            if (!hit) failed = true
        }
        if (failed) throw GradleException("[e2e] 断言失败（设备 $serial）——完整日志见 logcat")
        println("[e2e] 全链通过 (device=$serial)")
    }
}

/**
 * 一机多号 e2e：project.yaml virtualEnvModel=MULTI + 测试模块驱动用户切换。
 * 断言：默认用户首次启动 → 切 user_1（数据隔离，marker 为空）→ 切回 default_0（数据保留）。
 */
tasks.register("e2eVenv") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-venv] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-venv] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-venv-ws")
        ws.deleteRecursively()

        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        val yaml = File(ws, "project.yaml")
        val yamlText = yaml.readText()
        check(yamlText.contains("virtualEnvModel: DISABLE")) {
            "project.yaml 缺少 virtualEnvModel 字段：\n$yamlText"
        }
        yaml.writeText(yamlText.replace("virtualEnvModel: DISABLE", "virtualEnvModel: MULTI")
            .replace("syscallGuard: false", "syscallGuard: true"))
        File(ws, "module/src/main/java/ratel/module/Main.java").writeText(
            File(project.projectDir, "venv/ratel/module/Main.java").readText()
        )
        // native 测试模块：模块初始化时用 __system_property_get 读 ro.serialno 并打日志
        File(ws, "module/src/main/jni/nativemodule.c").writeText(
            File(project.projectDir, "venv/jni/nativemodule.c").readText()
        )

        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()

        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-venv] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")

        fun logs(): String = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        fun clearLogs() {
            runCmd(adbPath, "-s", serial, "logcat", "-c", capture = true)
        }
        fun launch(vararg extra: String) {
            // 每次启动前 force-stop：保证新进程重新走 Bootstrap（否则 am start 会把
            // intent 投递到栈顶 Activity 的 onNewIntent，不触发 onResume）
            runCmd(adbPath, "-s", serial, "shell", "am", "force-stop", "com.ratel.e2ehost",
                capture = true)
            val cmd = mutableListOf(
                adbPath, "-s", serial, "shell", "am", "start", "-n",
                "com.ratel.e2ehost/.MainActivity"
            )
            cmd.addAll(extra)
            runCmd(*cmd.toTypedArray(), capture = true)
        }
        fun expect(log: String, needle: String, what: String) {
            val hit = log.contains(needle)
            println("[e2e-venv] ${if (hit) "PASS" else "FAIL"} $what")
            if (!hit) throw GradleException("[e2e-venv] 断言失败: $what（期望包含 $needle）")
        }
        fun fpOf(log: String): String {
            val m = Regex("venv-fp=([^\\r\\n]+)").find(log)
                ?: throw GradleException("[e2e-venv] 缺少 venv-fp 日志")
            return m.groupValues[1].trim()
        }
        fun locOf(log: String): String {
            val m = Regex("venv-loc=([^\\r\\n]+)").find(log)
                ?: throw GradleException("[e2e-venv] 缺少 venv-loc 日志")
            return m.groupValues[1].trim()
        }
        fun insOf(log: String): String {
            val m = Regex("venv-install=([^\\r\\n]+)").find(log)
                ?: throw GradleException("[e2e-venv] 缺少 venv-install 日志")
            return m.groupValues[1].trim()
        }
        fun ftOf(log: String): String {
            val m = Regex("venv-filetime=([^\\r\\n]+)").find(log)
                ?: throw GradleException("[e2e-venv] 缺少 venv-filetime 日志")
            return m.groupValues[1].trim()
        }
        fun bootOf(log: String): String {
            val m = Regex("venv-bootid=([^\\r\\n]+)").find(log)
                ?: throw GradleException("[e2e-venv] 缺少 venv-bootid 日志")
            return m.groupValues[1].trim()
        }
        fun waitFor(needle: String, timeoutMs: Long = 30000): String {
            val deadline = System.currentTimeMillis() + timeoutMs
            var l = ""
            while (System.currentTimeMillis() < deadline) {
                l = logs()
                if (l.contains(needle)) return l
                Thread.sleep(500)
            }
            return l
        }
        fun memOf(log: String): String =
            Regex("venv-mem=(\\d+)").find(log)?.groupValues?.get(1) ?: ""
        fun blkOf(log: String): String =
            Regex("venv-blocks=(-?\\d+)").find(log)?.groupValues?.get(1) ?: ""
        fun buildOf(log: String): String =
            Regex("venv-build=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun settingsOf(log: String): String =
            Regex("venv-settings=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun buildPropOf(log: String): String =
            Regex("venv-buildprop=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun verOf(log: String): String =
            Regex("venv-ver=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun extraOf(log: String): String =
            Regex("venv-extra=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun carrierOf(log: String): String =
            Regex("venv-carrier=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""
        fun btOf(extra: String): String =
            Regex(";bt=([^;]*)").find(extra)?.groupValues?.get(1) ?: ""

        // step1: 默认用户首次启动
        clearLogs()
        launch()
        var log = waitFor("venv-ver=")
        expect(log, "virtualEnv: model=MULTI user=default_0", "step1 运行时初始化 default_0")
        expect(log, "virtualEnv: redirect com.ratel.e2ehost", "step1 目录重定向已安装")
        expect(log, "venv-before=[]", "step1 default_0 首次启动数据为空")
        expect(log, "venv-after=[<default_0>]", "step1 default_0 数据写入")
        val fp1 = fpOf(log)
        val imei1 = Regex("imei=([^;]+)").find(fp1)?.groupValues?.get(1)
        check(!fp1.contains("ERR:")) { "step1 指纹读取异常: $fp1" }
        check(imei1 != null && imei1.length == 15 && imei1.all { it.isDigit() }) {
            "step1 IMEI 未伪装: $fp1"
        }
        println("[e2e-venv] PASS step1 指纹已伪装: $fp1")
        val serial1 = Regex("serial=([^;]+)").find(fp1)?.groupValues?.get(1) ?: ""
        check(serial1.isNotEmpty()) { "step1 serial 解析失败: $fp1" }
        expect(log, "native serial=" + serial1, "step1 native 系统属性伪装生效")
        val loc1 = locOf(log)
        check(!loc1.contains("ERR:") && !loc1.contains("null")) { "step1 定位未伪装: $loc1" }
        println("[e2e-venv] PASS step1 定位已伪装: $loc1")
        val em = Regex("venv-elapsed=(\\d+),(\\d+)").find(log)
        check(em != null) { "step1 缺少 venv-elapsed 日志" }
        val et1 = em.groupValues[1].toLong()
        val en1 = em.groupValues[2].toLong()
        check(et1 > 0 && en1 > 0 && Math.abs(et1 - en1) <= 2000) {
            "step1 elapsedRealtime/elapsedRealtimeNanos 不一致: $et1 vs $en1"
        }
        println("[e2e-venv] PASS step1 elapsedRealtime 抖动生效: $et1 / $en1")
        val ins1 = insOf(log)
        check(ins1.all { it.isDigit() } && ins1.toLong() > 0) { "step1 安装时间异常: $ins1" }
        println("[e2e-venv] PASS step1 安装时间已伪装: $ins1")
        val ft1 = ftOf(log)
        check(ft1.all { it.isDigit() } && ft1.toLong() > 0) { "step1 apk mtime 异常: $ft1" }
        println("[e2e-venv] PASS step1 apk mtime 已伪装: $ft1")
        val b1 = bootOf(log)
        check(b1.isNotEmpty() && !b1.contains("ERR:")) { "step1 boot_id 读取异常: $b1" }
        println("[e2e-venv] PASS step1 boot_id 已伪装: $b1")
        expect(log, "venv-sdcard-before=[]", "step1 SdcardFake 首次为空")
        expect(log, "venv-sdcard-after=[<default_0>]", "step1 SdcardFake 写入")
        expect(log, "venv-vsys=[N]", "step1 native syscall() 路径重定向（/sdcard 写入）")
        expect(log, "venv-rawsvc=[R]", "step1 内联 svc 裸 syscall 被 svc trap 守护重定向")
        val mem1 = memOf(log)
        check(mem1.isNotEmpty() && mem1.toLong() > 0) { "step1 内存总量异常: $mem1" }
        val blk1 = blkOf(log)
        check(blk1.isNotEmpty()) { "step1 statvfs 块数缺失" }
        println("[e2e-venv] PASS step1 SizeFake: mem=$mem1 blocks=$blk1")
        val build1 = buildOf(log)
        val settings1 = settingsOf(log)
        val bp1 = buildPropOf(log)
        check(build1.isNotEmpty() && !build1.contains("ERR:")) { "step1 Build 伪装异常: $build1" }
        check(settings1.isNotEmpty() && !settings1.contains("ERR:")) { "step1 Settings 伪装异常: $settings1" }
        check(bp1.isNotEmpty() && !bp1.contains("ERR:")) { "step1 build.prop 伪装异常: $bp1" }
        println("[e2e-venv] PASS step1 Build/Settings/build.prop 伪装: $build1 | $settings1 | $bp1")
        val rel1 = verOf(log).substringBefore('|')
        check(rel1.isNotEmpty() && build1.contains(":" + rel1 + "/")) {
            "step1 fingerprint 的 Android 版本未对齐 Build.VERSION.RELEASE: $rel1 vs $build1"
        }
        val extra1 = extraOf(log)
        val carrier1 = carrierOf(log)
        check(carrier1.startsWith("460") && carrier1.endsWith("|cn|cn")) { "step1 运营商伪装异常: $carrier1" }
        check(extra1.contains("inst=com.android.vending")) { "step1 安装来源伪装失败: $extra1" }
        check(extra1.contains("scan=0")) { "step1 Wi-Fi 扫描结果未清空: $extra1" }
        check(extra1.contains("debug=0/0/false")) { "step1 SystemProperties int/bool 伪装失败: $extra1" }
        val bt1 = btOf(extra1)
        check(bt1.startsWith("02:")) { "step1 蓝牙 MAC/名称伪装异常: $extra1" }
        println("[e2e-venv] PASS step1 版本一致/运营商/安装来源/扫描/网卡/蓝牙/SystemProperties 重载")
        // 签名代理只应替换宿主包：android 包的签名必须保持原样（否则 WebViewFactory 等校验失败）
        val sigParts = (Regex("venv-sigs=([^\\r\\n]+)").find(log)?.groupValues?.get(1) ?: "").trim().split("|")
        check(sigParts.size == 2 && sigParts[0].isNotEmpty() && !sigParts[0].startsWith("ERR:")
                && sigParts[1].isNotEmpty() && !sigParts[1].startsWith("ERR:")
                && sigParts[0] != sigParts[1]) {
            "step1 签名代理误替换了其它包签名（android 应与宿主不同）: $sigParts"
        }
        println("[e2e-venv] PASS step1 签名代理仅替换宿主包，android 包签名保持原样")

        // step2: 切到 user_1
        clearLogs()
        launch("--es", "ratelSwitchUser", "user_1")
        log = waitFor("virtualEnv: switch -> user_1")
        expect(log, "venv-switch-target=user_1", "step2 收到切换指令")
        expect(log, "virtualEnv: switch -> user_1", "step2 切换到 user_1")

        // step3: user_1 启动（数据隔离）
        clearLogs()
        launch()
        log = waitFor("venv-ver=")
        expect(log, "virtualEnv: model=MULTI user=user_1", "step3 重启后用户为 user_1")
        expect(log, "venv-before=[]", "step3 user_1 看不到 default_0 数据")
        expect(log, "venv-after=[<user_1>]", "step3 user_1 数据写入")
        val fp3 = fpOf(log)
        check(!fp3.contains("ERR:")) { "step3 指纹读取异常: $fp3" }
        check(fp3 != fp1) { "step3 不同用户指纹应不同: $fp3" }
        println("[e2e-venv] PASS step3 user_1 指纹与 default_0 不同")
        val loc3 = locOf(log)
        check(loc3 != loc1) { "step3 不同用户定位应不同: $loc3" }
        println("[e2e-venv] PASS step3 user_1 定位与 default_0 不同")
        val ins3 = insOf(log)
        check(ins3 != ins1) { "step3 不同用户安装时间应不同: $ins3" }
        println("[e2e-venv] PASS step3 user_1 安装时间与 default_0 不同")
        val ft3 = ftOf(log)
        check(ft3 != ft1) { "step3 不同用户 apk mtime 应不同: $ft3" }
        println("[e2e-venv] PASS step3 user_1 apk mtime 与 default_0 不同")
        val b3 = bootOf(log)
        check(b3 != b1) { "step3 不同用户 boot_id 应不同: $b3" }
        println("[e2e-venv] PASS step3 user_1 boot_id 与 default_0 不同")
        expect(log, "venv-sdcard-before=[]", "step3 user_1 看不到 default_0 sdcard 数据")
        expect(log, "venv-sdcard-after=[<user_1>]", "step3 user_1 sdcard 写入")
        // 切用户会杀进程，系统可能自动重启一次当前 Activity（进程被拉起即再写一笔），
        // 所以这里只要求文件内容全是本用户的 N/R（不含跨用户内容），不卡精确个数。
        val v3 = Regex("venv-vsys=\\[(N+)\\]").find(log)?.groupValues?.get(1) ?: ""
        check(v3.isNotEmpty()) { "step3 native syscall 重定向文件应为非空 N 序列: [$v3]" }
        println("[e2e-venv] PASS step3 native syscall 重定向按用户隔离: ${v3.length} 个 N")
        val raw3 = Regex("venv-rawsvc=\\[(R+)\\]").find(log)?.groupValues?.get(1) ?: ""
        check(raw3.isNotEmpty()) { "step3 内联 svc 重定向文件应为非空 R 序列: [$raw3]" }
        println("[e2e-venv] PASS step3 内联 svc 重定向按用户隔离: ${raw3.length} 个 R")
        check(memOf(log) != mem1) { "step3 不同用户内存总量应不同" }
        check(blkOf(log) != blk1) { "step3 不同用户 statvfs 块数应不同" }
        println("[e2e-venv] PASS step3 SizeFake 跨用户不同")
        check(buildOf(log) != build1) { "step3 不同用户 Build 画像应不同" }
        check(settingsOf(log) != settings1) { "step3 不同用户 Settings 指纹应不同" }
        check(buildPropOf(log) != bp1) { "step3 不同用户 build.prop 应不同" }
        println("[e2e-venv] PASS step3 Build/Settings/build.prop 跨用户不同")
        check(btOf(extraOf(log)) != bt1) { "step3 不同用户蓝牙 MAC 应不同" }
        println("[e2e-venv] PASS step3 蓝牙 MAC 跨用户不同")

        // step4: 切回 default_0
        clearLogs()
        launch("--es", "ratelSwitchUser", "default_0")
        log = waitFor("virtualEnv: switch -> default_0")
        expect(log, "virtualEnv: switch -> default_0", "step4 切换回 default_0")

        // step5: default_0 数据保留
        clearLogs()
        launch()
        log = waitFor("venv-ver=")
        expect(log, "venv-user=default_0", "step5 重启后用户为 default_0")
        expect(log, "venv-before=[<default_0>]", "step5 default_0 数据保留")
        val fp5 = fpOf(log)
        check(fp5 == fp1) { "step5 同用户指纹应稳定: $fp1 vs $fp5" }
        println("[e2e-venv] PASS step5 default_0 指纹稳定")
        val loc5 = locOf(log)
        check(loc5 == loc1) { "step5 同用户定位应稳定: $loc1 vs $loc5" }
        println("[e2e-venv] PASS step5 default_0 定位稳定")
        val ins5 = insOf(log)
        check(ins5 == ins1) { "step5 同用户安装时间应稳定: $ins1 vs $ins5" }
        println("[e2e-venv] PASS step5 default_0 安装时间稳定")
        val ft5 = ftOf(log)
        check(ft5 == ft1) { "step5 同用户 apk mtime 应稳定: $ft1 vs $ft5" }
        println("[e2e-venv] PASS step5 default_0 apk mtime 稳定")
        val b5 = bootOf(log)
        check(b5 == b1) { "step5 同用户 boot_id 应稳定: $b1 vs $b5" }
        println("[e2e-venv] PASS step5 default_0 boot_id 稳定")
        expect(log, "venv-sdcard-before=[<default_0>]", "step5 default_0 sdcard 数据保留")
        val vsys5 = Regex("venv-vsys=\\[(N+)\\]").find(log)?.groupValues?.get(1) ?: ""
        check(vsys5.length >= 3) { "step5 native syscall 重定向文件应保留历史（至少 3 个 N）: [$vsys5]" }
        println("[e2e-venv] PASS step5 native syscall 重定向同用户可见既有文件: ${vsys5.length} 个 N")
        val raw5 = Regex("venv-rawsvc=\\[(R+)\\]").find(log)?.groupValues?.get(1) ?: ""
        check(raw5.length >= 3) { "step5 内联 svc 重定向文件应保留历史（至少 3 个 R）: [$raw5]" }
        println("[e2e-venv] PASS step5 内联 svc 重定向同用户可见既有文件: ${raw5.length} 个 R")
        check(memOf(log) == mem1) { "step5 同用户内存总量应稳定" }
        check(blkOf(log) == blk1) { "step5 同用户 statvfs 块数应稳定" }
        println("[e2e-venv] PASS step5 SizeFake 同用户稳定")
        check(buildOf(log) == build1) { "step5 同用户 Build 画像应稳定" }
        check(settingsOf(log) == settings1) { "step5 同用户 Settings 指纹应稳定" }
        check(buildPropOf(log) == bp1) { "step5 同用户 build.prop 应稳定" }
        println("[e2e-venv] PASS step5 Build/Settings/build.prop 同用户稳定")
        check(btOf(extraOf(log)) == bt1) { "step5 同用户蓝牙 MAC 应稳定" }
        check(carrierOf(log) == carrier1) { "step5 同用户运营商应稳定" }
        println("[e2e-venv] PASS step5 蓝牙 MAC/运营商同用户稳定")

        // step6: 一键新机（resetEnv）——当前用户不变，数据清空、设备指纹重置
        try {
            runCmd(adbPath, "-s", serial, "shell", "content", "call",
                "--uri", "content://com.ratel.e2ehost.ratel.control",
                "--method", "resetEnv")
        } catch (e: Exception) {
            println("[e2e-venv] resetEnv content call 结束（进程被杀）：${e.message?.lineSequence()?.first()}")
        }
        Thread.sleep(2000)
        clearLogs()
        launch()
        log = waitFor("venv-ver=")
        expect(log, "venv-user=default_0", "step6 一键新机后用户不变")
        expect(log, "venv-before=[]", "step6 一键新机后数据清空")
        expect(log, "venv-vsys=[N]", "step6 一键新机后 native syscall 文件重置")
        expect(log, "venv-rawsvc=[R]", "step6 一键新机后内联 svc 文件重置")
        val fp6 = fpOf(log)
        check(fp6.isNotEmpty() && fp6 != fp1) { "step6 一键新机后指纹应重置: $fp1 vs $fp6" }
        println("[e2e-venv] PASS step6 一键新机：数据清空 + 指纹重置")
        check(buildOf(log) != build1) { "step6 一键新机后 Build 画像应变化" }
        check(settingsOf(log) != settings1) { "step6 一键新机后 Settings 指纹应变化" }
        check(buildPropOf(log) != bp1) { "step6 一键新机后 build.prop 应变化" }
        println("[e2e-venv] PASS step6 一键新机后 Build/Settings/build.prop 变化")
        check(btOf(extraOf(log)) != bt1) { "step6 一键新机后蓝牙 MAC 应变化" }
        println("[e2e-venv] PASS step6 一键新机后蓝牙 MAC 变化")
        println("[e2e-venv] 全链通过 (device=$serial)")
    }
}

/**
 * 云端热发 e2e：宿主内起 HTTP 服务提供 config.json + module.apk（adb reverse 映射设备 127.0.0.1），
 * 第一次启动拉取落盘、第二次启动加载热发模块（embed 置空）。
 */
tasks.register("e2eHot") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-hot] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-hot] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-hot-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)

        val server = HttpServer.create(InetSocketAddress("0.0.0.0", 0), 0)
        val port = server.address.port
        var moduleApkBytes: ByteArray? = null
        val configJson = """{"status":0,"data":[{"fileHash":"hotmod1","ossUrl":"http://127.0.0.1:$port/module.apk","modulePkgName":"ratel.module","enable":true}]}"""
        server.createContext("/config.json", HttpHandler { ex ->
            val b = configJson.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        })
        server.createContext("/module.apk", HttpHandler { ex ->
            val b = moduleApkBytes ?: ByteArray(0)
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        })
        server.executor = Executors.newCachedThreadPool()
        server.start()
        // adb reverse：真机与模拟器通用（设备 127.0.0.1:port → 宿主 port）
        runCmd(adbPath, "-s", serial, "reverse", "tcp:$port", "tcp:$port")

        try {
            val yaml = File(ws, "project.yaml")
            var t = yaml.readText()
            check(t.contains("embed: module/dist/module.apk")) { "project.yaml 缺少默认 embed:\n$t" }
            t = t.replace("  embed: module/dist/module.apk", "  embed: null")
            check(t.contains("hotModule:\n  url: ''")) { "project.yaml 缺少 hotModule.url 字段:\n$t" }
            t = t.replace("hotModule:\n  url: ''",
                "hotModule:\n  url: 'http://127.0.0.1:$port/config.json'")
            yaml.writeText(t)

            runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
            val moduleApk = File(ws, "module/dist/module.apk")
            check(moduleApk.isFile) { "module.apk 未生成: $moduleApk" }
            moduleApkBytes = moduleApk.readBytes()
            val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()

            try {
                runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
            } catch (e: Exception) {
                println("[e2e-hot] uninstall 跳过")
            }
            installApk(serial, outApk, "com.ratel.e2ehost")

            fun logs(): String = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
            fun clearLogs() {
                runCmd(adbPath, "-s", serial, "logcat", "-c", capture = true)
            }
            fun launch() {
                runCmd(adbPath, "-s", serial, "shell", "am", "force-stop", "com.ratel.e2ehost",
                    capture = true)
                runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
                    "com.ratel.e2ehost/.MainActivity", capture = true)
            }
            fun expect(log: String, needle: String, what: String) {
                val hit = log.contains(needle)
                println("[e2e-hot] ${if (hit) "PASS" else "FAIL"} $what")
                if (!hit) throw GradleException("[e2e-hot] 断言失败: $what（期望包含 $needle）")
            }
            // 轮询等待日志出现（lsplant 初始化在机器繁忙时可能耗时数秒，固定 sleep 会 flaky）
            fun waitFor(needle: String, timeoutMs: Long = 30000): String {
                val deadline = System.currentTimeMillis() + timeoutMs
                var l = ""
                while (System.currentTimeMillis() < deadline) {
                    l = logs()
                    if (l.contains(needle)) {
                        return l
                    }
                    Thread.sleep(500)
                }
                return l
            }

            // 第一次启动：拉取并下载（embed 为空，此时不加载模块）
            clearLogs()
            launch()
            var log = waitFor("hotModule: downloaded module.apk")
            expect(log, "hotModule: url=", "第一次启动读取热发配置")
            expect(log, "hotModule: downloaded module.apk", "热发模块已下载")

            // 第二次启动：加载热发模块
            clearLogs()
            launch()
            log = waitFor("onResume -> ")
            expect(log, "hot module loaded: module.apk", "第二次启动加载热发模块")
            expect(log, "module entry ok", "热发模块入口执行")
            expect(log, "onResume -> ", "热发模块 hook 生效")
            println("[e2e-hot] 全链通过 (device=$serial)")
        } finally {
            try {
                runCmd(adbPath, "-s", serial, "reverse", "--remove", "tcp:$port")
            } catch (e: Exception) {
                println("[e2e-hot] reverse 清理跳过")
            }
            server.stop(0)
        }
    }
}

/**
 * 群控控制通道 e2e：manifest 注入的 <pkg>.ratel.control provider
 * （content call 驱动：status / getClientInfo / executeCmd / switchEnv → 重启后生效）。
 */
tasks.register("e2eCtl") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-ctl] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-ctl] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-ctl-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        val yaml = File(ws, "project.yaml")
        yaml.writeText(yaml.readText().replace("virtualEnvModel: DISABLE", "virtualEnvModel: MULTI"))

        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-ctl] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")

        val uri = "content://com.ratel.e2ehost.ratel.control"
        fun logs(): String = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        fun clearLogs() {
            runCmd(adbPath, "-s", serial, "logcat", "-c", capture = true)
        }
        fun launch() {
            runCmd(adbPath, "-s", serial, "shell", "am", "force-stop", "com.ratel.e2ehost", capture = true)
            runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
                "com.ratel.e2ehost/.MainActivity", capture = true)
        }
        fun call(method: String, arg: String = ""): String {
            val cmd = mutableListOf(adbPath, "-s", serial, "shell", "content", "call",
                "--uri", uri, "--method", method)
            if (arg.isNotEmpty()) {
                cmd.addAll(listOf("--arg", arg))
            }
            return runCmd(*cmd.toTypedArray(), capture = true)
        }
        fun expect(text: String, needle: String, what: String) {
            val hit = text.contains(needle)
            println("[e2e-ctl] ${if (hit) "PASS" else "FAIL"} $what")
            if (!hit) throw GradleException("[e2e-ctl] 断言失败: $what（期望包含 $needle）\n$text")
        }
        fun waitFor(needle: String, timeoutMs: Long = 30000): String {
            val deadline = System.currentTimeMillis() + timeoutMs
            var l = ""
            while (System.currentTimeMillis() < deadline) {
                l = logs()
                if (l.contains(needle)) return l
                Thread.sleep(500)
            }
            return l
        }

        clearLogs()
        launch()
        waitFor("ratel bootstrap done")

        val status = call("multiUserStatus")
        expect(status, "\"nowUser\":\"default_0\"", "multiUserStatus.nowUser")
        expect(status, "\"isMultiVirtualEnv\":true", "multiUserStatus.isMultiVirtualEnv")

        val info = call("getClientInfo")
        expect(info, "\"packageName\":\"com.ratel.e2ehost\"", "getClientInfo.packageName")

        val st = call("getStatus")
        expect(st, "\"originCertCount\":1", "getStatus 原始证书数量")
        expect(st, "\"originCertSha256\":\"", "getStatus 原始证书指纹")
        // 证书写入管理：运行时假签名覆盖（app 可见签名经签名代理改写）
        val shaBase = Regex("\"originCertSha256\":\"([0-9a-f]+)\"").find(st)?.groupValues?.get(1) ?: ""
        check(shaBase.isNotEmpty()) { "originCertSha256 解析失败: $st" }
        expect(call("getAppSignatureSha256"), shaBase, "默认 app 可见签名 == 原始证书指纹")
        expect(call("setSignatureOverride", "aGVsbG8="), "true", "setSignatureOverride")
        // 包管理器会缓存 PackageInfo → 假签名重启进程后生效
        clearLogs()
        launch()
        waitFor("ratel bootstrap done")
        expect(call("getAppSignatureSha256"),
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            "假签名重启后生效（sha256(hello)）")
        expect(call("clearSignatureOverride"), "true", "clearSignatureOverride")
        clearLogs()
        launch()
        waitFor("ratel bootstrap done")
        expect(call("getAppSignatureSha256"), shaBase, "清除假签名后恢复原始证书指纹")
        expect(call("updateHookStatus", "true"), "true", "updateHookStatus")
        expect(call("getHotmoduleStatus"), "result=false", "getHotmoduleStatus（未配置热发）")
        expect(call("updateHotmoduleStatus", "false"), "true", "updateHotmoduleStatus")
        expect(call("getScheduledTasks"), "result=[]", "getScheduledTasks 初始为空")
        expect(call("cancelScheduledTasks"), "true", "cancelScheduledTasks")
        expect(call("getSignatureOverride"), "result=", "getSignatureOverride")

        val cmdOut = call("executeCmd", "echo ratel-ctl-ok")
        expect(cmdOut, "ratel-ctl-ok", "executeCmd 执行")

        // 切用户（会杀进程，content call 可能报错——状态已落盘），重启后验证
        try {
            call("switchEnv", "user_1")
        } catch (e: Exception) {
            println("[e2e-ctl] switchEnv content call 结束（进程被杀）：${e.message?.lineSequence()?.first()}")
        }
        Thread.sleep(2000)
        clearLogs()
        launch()
        val log = waitFor("virtualEnv: model=MULTI user=user_1")
        expect(log, "virtualEnv: model=MULTI user=user_1", "switchEnv 重启后生效")

        // 群控定时任务：3 秒后切到 sched_user（到点杀进程，重启后校验）
        clearLogs()
        val sched = call("scheduleTask", "action=switchEnv,arg=sched_user,delayMs=3000")
        expect(sched, "true", "scheduleTask 登记")
        val mid = waitFor("scheduler: execute switchEnv sched_user")
        expect(mid, "scheduler: execute switchEnv sched_user", "调度任务执行")
        clearLogs()
        launch()
        val log2 = waitFor("virtualEnv: model=MULTI user=sched_user")
        expect(log2, "virtualEnv: model=MULTI user=sched_user", "调度任务 switchEnv 重启后生效")
        println("[e2e-ctl] 全链通过 (device=$serial)")
    }
}

/**
 * Xposed 兼容层 e2e：模块实现 IXposedHookLoadPackage + XposedHelpers.findAndHookMethod，
 * runtime 识别为 Xposed 入口并回调，hook 真实触发。
 */
tasks.register("e2eXposed") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-xposed] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-xposed] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-xposed-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        File(ws, "module/src/main/java/ratel/module/Main.java").writeText(
            File(project.projectDir, "xposed/ratel/module/Main.java").readText()
        )
        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-xposed] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.e2ehost/.MainActivity", capture = true)
        Thread.sleep(7000)
        val log = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        val needles = listOf(
            "xposed module entry ok",
            "xposed compat entry package=com.ratel.e2ehost",
            "xposed onResume -> com.ratel.e2ehost.MainActivity",
            "xposed invokeOriginal ok=true",
            "xposed ctor before",
            "xposed ctor after"
        )
        var failed = false
        for (n in needles) {
            val hit = log.contains(n)
            println("[e2e-xposed] ${if (hit) "PASS" else "FAIL"} $n")
            if (!hit) failed = true
        }
        if (failed) throw GradleException("[e2e-xposed] 断言失败（设备 $serial）")
        println("[e2e-xposed] 全链通过 (device=$serial)")
    }
}

/**
 * Rposed 兼容层 e2e：旧 1.x 模块入口（IRposedHookLoadPackage）+ RposedHelpers hook。
 */
tasks.register("e2eRposed") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-rposed] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-rposed] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-rposed-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        File(ws, "module/src/main/java/ratel/module/Main.java").writeText(
            File(project.projectDir, "rposed/ratel/module/Main.java").readText()
        )
        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-rposed] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.e2ehost/.MainActivity", capture = true)
        Thread.sleep(7000)
        val log = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        val needles = listOf(
            "rposed compat entry package=com.ratel.e2ehost",
            "rposed onResume -> com.ratel.e2ehost.MainActivity",
            "rposed invokeOriginal ok=true"
        )
        var failed = false
        for (n in needles) {
            val hit = log.contains(n)
            println("[e2e-rposed] ${if (hit) "PASS" else "FAIL"} $n")
            if (!hit) failed = true
        }
        if (failed) throw GradleException("[e2e-rposed] 断言失败（设备 $serial）")
        println("[e2e-rposed] 全链通过 (device=$serial)")
    }
}

/**
 * manager app e2e：受管应用（manifest 注入 com.ratel.managed meta-data）被 manager 扫描到。
 */
tasks.register("e2eManager") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease", ":examples:manager:assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-manager] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-manager] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-manager-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()

        val managerApk = File(rootProject.projectDir,
                "examples/manager/build/outputs/apk/release").listFiles { f: File ->
            f.name.endsWith(".apk")
        }?.firstOrNull() ?: throw GradleException("manager apk 未生成")

        for (pkg in listOf("com.ratel.e2ehost", "com.ratel.manager")) {
            try {
                runCmd(adbPath, "-s", serial, "uninstall", pkg, capture = true)
            } catch (e: Exception) {
                // 未安装忽略
            }
        }
        installApk(serial, outApk, "com.ratel.e2ehost")
        installApk(serial, managerApk, "com.ratel.manager")
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.manager/.MainActivity", capture = true)
        Thread.sleep(7000)
        val log = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        val needles = listOf(
            "RatelManager: managed apps:",
            "RatelManager: managed: com.ratel.e2ehost"
        )
        var failed = false
        for (n in needles) {
            val hit = log.contains(n)
            println("[e2e-manager] ${if (hit) "PASS" else "FAIL"} $n")
            if (!hit) failed = true
        }
        if (failed) throw GradleException("[e2e-manager] 断言失败（设备 $serial）")

        // 无障碍服务：adb 启用 → 服务连接日志（群控自动化入口）
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "settings", "put", "secure",
            "enabled_accessibility_services",
            "com.ratel.manager/com.ratel.manager.RatelAccessibilityService", capture = true)
        runCmd(adbPath, "-s", serial, "shell", "settings", "put", "secure",
            "accessibility_enabled", "1", capture = true)
        Thread.sleep(4000)
        val accLog = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        val accHit = accLog.contains("RatelAccessibility connected")
        println("[e2e-manager] ${if (accHit) "PASS" else "FAIL"} 无障碍服务连接")
        if (!accHit) throw GradleException("[e2e-manager] 无障碍服务未连接（设备 $serial）")

        fun pidOf(pkg: String): String = try {
            runCmd(adbPath, "-s", serial, "shell", "pidof", pkg, capture = true).trim()
        } catch (e: Exception) {
            ""
        }
        // 守护：watch e2ehost → app 自杀 → watchdog 调 provider 拉起进程
        runCmd(adbPath, "-s", serial, "shell", "content", "call",
            "--uri", "content://com.ratel.manager.control",
            "--method", "watch", "--arg", "com.ratel.e2ehost", capture = true)
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.e2ehost/.MainActivity", capture = true)
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.manager/.MainActivity", capture = true)
        // 等 host 进程起来（真机/MIUI 启动可能有延迟）
        var waitUp = 0
        while (pidOf("com.ratel.e2ehost").isEmpty() && waitUp < 30) {
            Thread.sleep(500)
            waitUp++
        }
        val pidBefore = pidOf("com.ratel.e2ehost")
        check(pidBefore.isNotEmpty()) { "e2ehost 未启动（设备 $serial）" }
        // 让 app 自杀（provider killMe）——am kill 在模拟器上不可靠，run-as kill 在 API 33 被拒；
        // 进程自杀不置 stopped 状态，watchdog 的 provider ping 可重新拉起
        try {
            runCmd(adbPath, "-s", serial, "shell", "content", "call",
                "--uri", "content://com.ratel.e2ehost.ratel.control",
                "--method", "killMe", capture = true)
        } catch (e: Exception) {
            // 进程自杀时 content call 可能报错
        }
        // 等进程确实退出
        var waitDead = 0
        while (pidOf("com.ratel.e2ehost").isNotEmpty() && waitDead < 20) {
            Thread.sleep(500)
            waitDead++
        }
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        Thread.sleep(12000)
        val pidAfter = pidOf("com.ratel.e2ehost")
        val wdLog = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        val restored = pidAfter.isNotEmpty()
        val wdHit = wdLog.contains("RatelWatchDog: ping com.ratel.e2ehost -> ok")
                || wdLog.contains("startActivity fallback")
        // MIUI 等 ROM 会拦截跨应用唤醒（provider 与 startActivity 都会弹「关联启动」确认框）；
        // 设备锁屏/未授权时无法自动拉起 → 明确 SKIP 而非误报 PASS/FAIL
        val romBlocked = wdLog.contains("WakePathChecker")
                || wdLog.contains("MIUILOG-AutoStart")
                || wdLog.contains("CHECK_ALLOW_START_ACTIVITY")
        if (restored) {
            println("[e2e-manager] PASS 守护拉起 app 进程（pid $pidBefore -> $pidAfter）")
        } else if (romBlocked) {
            println("[e2e-manager] SKIP 守护拉起：ROM 拦截跨应用唤醒（需授予 manager 自启动/关联启动权限且设备解锁）")
        } else {
            println("[e2e-manager] FAIL 守护拉起 app 进程（pid $pidBefore -> $pidAfter）")
            throw GradleException("[e2e-manager] 守护断言失败（设备 $serial）")
        }
        if (wdHit) {
            println("[e2e-manager] PASS watchdog ping 日志")
        } else if (romBlocked) {
            println("[e2e-manager] SKIP watchdog ping 日志（同上 ROM 拦截）")
        } else {
            println("[e2e-manager] FAIL watchdog ping 日志")
            throw GradleException("[e2e-manager] 守护断言失败（设备 $serial）")
        }
        println("[e2e-manager] 全链通过 (device=$serial)")
    }
}

/**
 * SuperAppium e2e：模块用 1.x UI XPath 引擎对当前 Activity 的 View 树求值。
 */
tasks.register("e2eSuperAppium") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-superappium] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-superappium] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-superappium-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        File(ws, "module/src/main/java/ratel/module/Main.java").writeText(
            File(project.projectDir, "superappium/ratel/module/Main.java").readText()
        )
        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-superappium] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")
        runCmd(adbPath, "-s", serial, "logcat", "-c")
        runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
            "com.ratel.e2ehost/.MainActivity", capture = true)
        var log = ""
        val deadline = System.currentTimeMillis() + 30000
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            log = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
            if (log.contains("RatelSuperAppium")) break
        }
        val m = Regex("superappium xpath nodes=(\\d+)").find(log)
        val nodes = m?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val failed = log.contains("superappium failed:")
        println("[e2e-superappium] ${if (nodes > 0 && !failed) "PASS" else "FAIL"} xpath nodes=$nodes failed=$failed")
        if (nodes <= 0 || failed) throw GradleException("[e2e-superappium] 断言失败（设备 $serial）")
        println("[e2e-superappium] 全链通过 (device=$serial)")
    }
}

/**
 * INSTALL 模式 e2e：设备指纹跨启动稳定；重装（apk mtime 变化）清数据并重置指纹。
 */
tasks.register("e2eInstall") {
    group = "ratel"
    dependsOn(":toolchain:installDist", "assembleRelease")
    outputs.upToDateWhen { false }

    doLast {
        var serial: String? = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
        if (serial == null) {
            serial = runCmd(adbPath, "devices", capture = true).lines()
                .filter { it.endsWith("\tdevice") }
                .firstOrNull()?.substringBefore("\t")
        }
        if (serial == null) {
            println("[e2e-install] 无已连接设备，跳过")
            return@doLast
        }
        println("[e2e-install] 目标设备: $serial")

        val ratelBin = File(rootProject.projectDir, "toolchain/build/install/ratel/bin/ratel").absolutePath
        val origin = File(project.buildDir, "outputs/apk/release/e2e-host-release.apk")
        val ws = File(project.buildDir, "e2e-install-ws")
        ws.deleteRecursively()
        runCmd(ratelBin, "init", origin.absolutePath, "-o", ws.absolutePath)
        val yaml = File(ws, "project.yaml")
        yaml.writeText(yaml.readText().replace("virtualEnvModel: DISABLE", "virtualEnvModel: INSTALL"))
        File(ws, "module/src/main/java/ratel/module/Main.java").writeText(
            File(project.projectDir, "venv/ratel/module/Main.java").readText()
        )
        runCmd("./gradlew", "ratelBuild", "-q", dir = ws)
        val outApk = File(ws, "out").listFiles { f: File -> f.name.endsWith("-ratel.apk") }!!.first()
        try {
            runCmd(adbPath, "-s", serial, "uninstall", "com.ratel.e2ehost", capture = true)
        } catch (e: Exception) {
            println("[e2e-install] uninstall 跳过")
        }
        installApk(serial, outApk, "com.ratel.e2ehost")

        fun logs(): String = runCmd(adbPath, "-s", serial, "logcat", "-d", capture = true)
        fun clearLogs() {
            runCmd(adbPath, "-s", serial, "logcat", "-c", capture = true)
        }
        fun launch() {
            runCmd(adbPath, "-s", serial, "shell", "am", "force-stop", "com.ratel.e2ehost", capture = true)
            runCmd(adbPath, "-s", serial, "shell", "am", "start", "-n",
                "com.ratel.e2ehost/.MainActivity", capture = true)
        }
        fun waitFor(needle: String, timeoutMs: Long = 30000): String {
            val deadline = System.currentTimeMillis() + timeoutMs
            var l = ""
            while (System.currentTimeMillis() < deadline) {
                l = logs()
                if (l.contains(needle)) return l
                Thread.sleep(500)
            }
            return l
        }
        fun fpOf(log: String): String =
            Regex("venv-fp=([^\\r\\n]+)").find(log)?.groupValues?.get(1)?.trim() ?: ""

        // 第一次启动：数据为空 + 指纹生成
        clearLogs()
        launch()
        var log = waitFor("venv-fp=")
        check(log.contains("venv-before=[]")) { "INSTALL 首次启动数据应为空\n$log" }
        val fp1 = fpOf(log)
        check(fp1.isNotEmpty()) { "INSTALL 指纹缺失" }
        println("[e2e-install] PASS 首次启动数据为空，指纹 $fp1")

        // 第二次启动（未重装）：数据保留 + 指纹稳定
        clearLogs()
        launch()
        log = waitFor("venv-fp=")
        check(log.contains("venv-before=[<null>]")) { "INSTALL 再次启动数据应保留\n$log" }
        val fp2 = fpOf(log)
        check(fp2 == fp1) { "INSTALL 指纹应跨启动稳定: $fp1 vs $fp2" }
        println("[e2e-install] PASS 未重装：数据保留、指纹稳定")

        // 模拟重装：pm install -r（保留数据），apk mtime 变化 → 检测到重装 → 清数据 + 重置指纹
        val remote = "/data/local/tmp/ratel-install-reinstall.apk"
        runCmd(adbPath, "-s", serial, "push", outApk.absolutePath, remote, capture = true)
        try {
            runCmd(adbPath, "-s", serial, "shell", "pm", "install", "-r", remote, capture = true)
        } catch (e: Exception) {
            runCmd(adbPath, "-s", serial, "shell", "su -c 'pm install -r $remote'", capture = true)
        }
        clearLogs()
        launch()
        log = waitFor("venv-fp=")
        check(log.contains("virtualEnv: INSTALL 检测到重装")) {
            "INSTALL 重装未被检测到\n$log"
        }
        check(log.contains("venv-before=[]")) { "INSTALL 重装后数据应被清空\n$log" }
        val fp3 = fpOf(log)
        check(fp3.isNotEmpty() && fp3 != fp1) { "INSTALL 重装后指纹应重置: $fp1 vs $fp3" }
        println("[e2e-install] PASS 重装后清数据 + 重置指纹（$fp1 -> $fp3）")
        println("[e2e-install] 全链通过 (device=$serial)")
    }
}
