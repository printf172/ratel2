package com.ratel.toolchain.command;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * ratel fix-adb-install —— 小米/MIUI/HyperOS 在无 SIM/未登录小米账号时启用 adb install。
 *
 * <p>原理（参考开源实现 CHERWING/xiaomi_usb_security_bypass 与
 * yanshen240-boop/hyperos-adb-install-fix）：</p>
 * <ul>
 *   <li>「USB 安装」底层是 persist 属性 {@code persist.security.adbinstall}，
 *       「USB 调试(安全设置)」是 {@code persist.security.adbinput}；root 直接 setprop 即可；</li>
 *   <li>HyperOS 还有手机管家第二道拦截：{@code remote_provider_preferences.xml} 的
 *       {@code permcenter_install_intercept_enabled} 要改成 false（要原地改，保留 inode/属主）；</li>
 *   <li>需要 root（Magisk / KernelSU / APatch），普通 adb 权限不够。</li>
 * </ul>
 *
 * <p>安全提示：这会降低设备安全性（任意拿到数据线者可 adb install / 模拟点击），
 * 只应在测试设备使用。</p>
 */
@Command(name = "fix-adb-install",
        description = "小米/MIUI/HyperOS：免 SIM/免账号启用 adb install（需 root）")
public class FixAdbInstallCommand implements Callable<Integer> {

    @Option(names = {"-s", "--serial"}, description = "设备序列号（多设备时）")
    String serial;

    private static final String SECCENTER_PREFS =
            "/data/data/com.miui.securitycenter/shared_prefs/remote_provider_preferences.xml";

    @Override
    public Integer call() throws Exception {
        File adb = locateAdb();
        if (adb == null) {
            System.err.println("adb 未找到：设置 ANDROID_HOME 或将 platform-tools 加入 PATH");
            return 1;
        }
        String uid = runCapture(adb, "shell", "su", "-c", "id");
        if (uid == null || !uid.contains("uid=0")) {
            System.err.println("未检测到 root（su -c id 没有 uid=0）。");
            System.err.println("该修复需要 root（Magisk/KernelSU/APatch）：普通 adb shell 无法改 persist 属性。");
            System.err.println("无 root 时可参考：https://github.com/CHERWING/xiaomi_usb_security_bypass 与");
            System.err.println("https://github.com/yanshen240-boop/hyperos-adb-install-fix");
            return 2;
        }
        System.out.println("检测到 root，开始设置 MIUI/HyperOS adb 安装属性…");
        runCapture(adb, "shell", "su", "-c", "setprop persist.security.adbinstall 1");
        runCapture(adb, "shell", "su", "-c", "setprop persist.security.adbinput 1");
        for (String prop : new String[]{
                "persist.security.adbinstall", "persist.security.adbinput"}) {
            String v = runCapture(adb, "shell", "getprop", prop);
            System.out.println("  " + prop + " = " + (v == null ? "?" : v.trim()));
        }

        // HyperOS 手机管家第二道拦截（原地改写保留 inode/SELinux context）
        String script = "f=" + SECCENTER_PREFS + "; "
                + "if [ -f \"$f\" ]; then "
                + "  sed -E 's/(name=\"security_adb_install_enable\"[^>]*value=\")false\"/\\1true\"/; "
                + "s/(name=\"permcenter_install_intercept_enabled\"[^>]*value=\")true\"/\\1false\"/' \"$f\" "
                + "> /data/local/tmp/ratel_prefs.xml.tmp && "
                + "  if ! grep -q 'name=\"permcenter_install_intercept_enabled\"' /data/local/tmp/ratel_prefs.xml.tmp; then "
                + "    awk 'BEGIN{added=0} { if (added==0 && $0 ~ /<\\/map>/) { print \"    <boolean name=\\\"permcenter_install_intercept_enabled\\\" value=\\\"false\\\" />\"; added=1 } print }' "
                + "      /data/local/tmp/ratel_prefs.xml.tmp > /data/local/tmp/ratel_prefs.xml.tmp2 && "
                + "    mv /data/local/tmp/ratel_prefs.xml.tmp2 /data/local/tmp/ratel_prefs.xml.tmp; "
                + "  fi; "
                + "  cat /data/local/tmp/ratel_prefs.xml.tmp > \"$f\" && "
                + "  rm -f /data/local/tmp/ratel_prefs.xml.tmp /data/local/tmp/ratel_prefs.xml.tmp2; "
                + "  am force-stop com.miui.securitycenter; "
                + "  echo '--- prefs ---'; grep -oE '(security_adb_install_enable|permcenter_install_intercept_enabled)[^/]*' \"$f\" 2>/dev/null; "
                + "else echo '未发现 com.miui.securitycenter prefs（非 HyperOS 或尚未初始化）'; fi";
        // 复杂脚本必须作为单参数交给远端 shell（adb shell 多参数是按空格拼接，会被外层 sh 拆散）；
        // base64 避免脚本内引号/分号与 adb/外层 shell 冲突。
        String b64 = java.util.Base64.getEncoder().encodeToString(
                script.getBytes(StandardCharsets.UTF_8));
        String out = runCapture(adb, "shell",
                "su -c 'echo " + b64 + " | base64 -d | sh'");
        if (out != null && !out.isBlank()) {
            System.out.println(out.trim());
        }
        System.out.println("完成：现在可试 adb install -r <apk>。");
        System.out.println("注意：开发者选项里的「USB 安装」开关 UI 仍可能显示关闭，不影响 adb install。");
        System.out.println("安全提示：persist.security.adbinput=1 会放开模拟点击，仅测试设备使用。");
        return 0;
    }

    private List<String> base(File adb) {
        List<String> cmd = new ArrayList<>();
        cmd.add(adb.getAbsolutePath());
        if (serial != null && !serial.isBlank()) {
            cmd.add("-s");
            cmd.add(serial);
        }
        return cmd;
    }

    private String runCapture(File adb, String... args) {
        try {
            List<String> cmd = base(adb);
            cmd.addAll(Arrays.asList(args));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes());
            p.waitFor();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static File locateAdb() {
        String home = System.getenv("ANDROID_HOME");
        if (home == null || home.isBlank()) {
            File mac = new File(System.getProperty("user.home"), "Library/Android/sdk");
            if (mac.isDirectory()) home = mac.getAbsolutePath();
        }
        if (home != null) {
            File adb = new File(home, "platform-tools/adb");
            if (adb.isFile()) return adb;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                File adb = new File(dir, System.getProperty("os.name").toLowerCase().contains("win")
                        ? "adb.exe" : "adb");
                if (adb.isFile()) return adb;
            }
        }
        return null;
    }
}
