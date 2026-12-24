plugins {
    `java-library`
}

// jar 输出到 dist-sdk 目录（toolchain 资源直连；工作区 sdk/ 分发给模块开发者）
tasks.named<Jar>("jar") {
    archiveBaseName.set("plugin-base")
    archiveClassifier.set("")
    archiveVersion.set("") // 文件名冻结：SDK 与引擎强绑定同版本发布
    destinationDirectory.set(layout.buildDirectory.dir("dist-sdk/ratel/sdk"))
}

// 语义门面层：随插件 dex 分发（插件 implementation 依赖），随插件混淆。
// 依赖 api 为 compileOnly——运行时由宿主 runtime dex 提供
tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
}

val androidJar: File = run {
    val home = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: File(System.getProperty("user.home"), "Library/Android/sdk").absolutePath
    val platforms = File(home, "platforms")
    val dirs = platforms.listFiles { f -> f.isDirectory && f.name.startsWith("android-") }
        ?.sortedBy { it.name } ?: emptyList()
    dirs.lastOrNull()?.resolve("android.jar")?.takeIf { it.isFile }
        ?: throw GradleException("android.jar not found under $platforms (set ANDROID_HOME)")
}

dependencies {
    compileOnly(project(":module-api:api"))
    // Xposed 兼容层源码（de.robv.android.xposed.*）引用了 android.* 类型；模块工程侧
    // 由 AGP 提供 android.jar，这里仅为 javac 提供 compileOnly（不打包）。android.jar
    // 是 Java 8 字节码（class 52），与 options.release=8 兼容。
    compileOnly(files(androidJar))
}

// 工作区释放清单：src/main/java 下全部 .java 相对路径。toolchain 把它打包为资源
// plugin-base-sources.txt，init 时按清单释放进模块工程（避免 toolchain 侧硬编码 150+ 文件）。
val writeSourcesManifest = tasks.register("writeSourcesManifest") {
    val srcDir = file("src/main/java")
    val manifest = layout.buildDirectory.file("generated/plugin-base-sources.txt")
    inputs.dir(srcDir)
    outputs.file(manifest)
    doLast {
        val files = fileTree(srcDir) { include("**/*.java") }.files
            .map { it.relativeTo(srcDir).path.replace('\\', '/') }
            .sorted()
        val target = manifest.get().asFile
        target.parentFile.mkdirs()
        target.writeText(files.joinToString("\n") + "\n")
    }
}
tasks.named("jar") {
    dependsOn(writeSourcesManifest)
}
