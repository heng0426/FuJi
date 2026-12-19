@file:Suppress("DEPRECATION")

import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 版本号与发布信息统一来自根目录 version.properties，避免 versionCode 与 tag 漂移
val versionFile = rootProject.file("version.properties")
val appVersion = Properties().apply {
    if (versionFile.exists()) versionFile.reader(Charsets.UTF_8).use { load(it) }
}
val appVersionCode = appVersion.getProperty("versionCode")?.toIntOrNull() ?: 1
val appVersionName = appVersion.getProperty("versionName") ?: "0.0.0"
val appMinSdk = appVersion.getProperty("minSdk")?.toIntOrNull() ?: 28
val appRepo = appVersion.getProperty("repo") ?: "heng0426/FuJi"
val appChangelog = appVersion.getProperty("changelog", "")
    .split("|")
    .map { it.trim() }
    .filter { it.isNotEmpty() }
val appMirrors = appVersion.getProperty("mirrors", "")
    .split("|")
    .map { it.trim() }
    .filter { it.startsWith("https://") }

// 签名配置不入库：keystore.properties 与 .jks 均在本机/离线备份中
val keystoreFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.reader(Charsets.UTF_8).use { load(it) }
}
val releaseStorePath = keystoreProps.getProperty("storeFile")?.trim().orEmpty()
val hasReleaseKey = keystoreFile.exists() && releaseStorePath.isNotEmpty() && file(releaseStorePath).isFile

android {
    namespace = "com.xiaofu.daily"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.xiaofu.daily"
        minSdk = appMinSdk
        // 保持 targetSdk = 34 以兼容 MIUI/HyperOS 侧载与自更新安装器策略
        // （配合前台 Activity ACTION_VIEW + FileProvider 实测在小米 11 可正常拉起安装页）
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField(
            "String",
            "UPDATE_REPO",
            "\"${appRepo.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 正式发布签名：keystore 与口令走 keystore.properties（已 gitignore）。
    // 之前复用 debug.keystore，换机/清 SDK 目录即换证书，无法覆盖升级，故迁移。
    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseKey) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "[FuJi] 未找到 keystore.properties，release 包将不签名；" +
                        "请从离线备份恢复 xiaofu-release.jks 后再出包。",
                )
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 迁移测试需要使用导出的 schema 快照
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

kotlin {
    compilerOptions {
        // Gradle 9.x 已移除 kotlinOptions DSL，用 compilerOptions 替代
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Room 导出 schema，供迁移测试与版本追踪
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

/**
 * 一键出包：assembleRelease + 复制到 dist/ + 生成 GitHub Release 需要的 update.json。
 *
 * 产物：
 * - dist/xiaofu.apk             发布用固定资源名（URL 恒定）
 * - dist/小福日常-v<版本>.apk    便于人工识别与存档
 * - dist/update.json            版本清单，随 Release 一起上传
 *
 * 用独立 Task 类而不是 doLast 闭包：闭包会捕获脚本对象，导致配置缓存无法序列化。
 */
abstract class ReleaseArtifactsTask : DefaultTask() {

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val repo: Property<String>

    @get:Input
    abstract val minSdk: Property<Int>

    @get:Input
    abstract val changelog: ListProperty<String>

    @get:Input
    abstract val mirrors: ListProperty<String>

    @get:Input
    abstract val releaseNotesExists: Property<Boolean>

    @get:Input
    abstract val signingReady: Property<Boolean>

    @get:InputFile
    abstract val apk: RegularFileProperty

    @get:OutputFile
    abstract val fixedApk: RegularFileProperty

    @get:OutputFile
    abstract val versionedApk: RegularFileProperty

    @get:OutputFile
    abstract val manifestFile: RegularFileProperty

    @TaskAction
    fun generate() {
        if (!signingReady.get()) {
            throw GradleException(
                "缺少 keystore.properties 或签名文件不存在，无法生成可覆盖升级的 release 包。" +
                    "请先恢复 xiaofu-release.jks 与 keystore.properties。",
            )
        }
        val code = versionCode.get()
        val name = versionName.get().trim()
        val notes = changelog.get()
        if (code <= 0) throw GradleException("version.properties 中的 versionCode 必须大于 0")
        if (name.isEmpty()) throw GradleException("version.properties 中的 versionName 不能为空")
        if (notes.isEmpty()) throw GradleException("version.properties 中的 changelog 不能为空")
        if (!releaseNotesExists.get()) {
            logger.warn("[FuJi] 提示：未找到 docs/发布说明-$name.md，正式发布前请补齐。")
        }
        val apkFile = apk.get().asFile
        if (!apkFile.isFile) throw GradleException("未找到 release 产物：${apkFile.absolutePath}")

        fixedApk.get().asFile.apply { parentFile.mkdirs() }
        apkFile.copyTo(fixedApk.get().asFile, overwrite = true)
        apkFile.copyTo(versionedApk.get().asFile, overwrite = true)

        val sha256 = MessageDigest.getInstance("SHA-256").run {
            apkFile.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    update(buffer, 0, read)
                }
            }
            digest().joinToString("") { "%02x".format(it) }
        }

        // 指向不可变的版本标签资产地址，避免检查与下载之间发版导致哈希错配
        val apkUrl = "https://github.com/${repo.get()}/releases/download/v$name/xiaofu.apk"
        val changelogJson = notes.joinToString(", ") { "\"${it.jsonEscape()}\"" }
        val mirrorsJson = mirrors.get().joinToString(", ") { "\"${it.jsonEscape()}\"" }
        val json = buildString {
            append("{\n")
            append("  \"versionCode\": $code,\n")
            append("  \"versionName\": \"${name.jsonEscape()}\",\n")
            append("  \"apkUrl\": \"${apkUrl.jsonEscape()}\",\n")
            append("  \"sha256\": \"$sha256\",\n")
            append("  \"sizeBytes\": ${apkFile.length()},\n")
            append("  \"minSdk\": ${minSdk.get()},\n")
            append("  \"changelog\": [$changelogJson],\n")
            append("  \"mirrors\": [$mirrorsJson],\n")
            append("  \"publishedAt\": \"${LocalDate.now()}\"\n")
            append("}\n")
        }
        manifestFile.get().asFile.writeText(json, Charsets.UTF_8)

        val sizeMb = String.format(Locale.US, "%.2f", apkFile.length() / 1024.0 / 1024.0)
        logger.lifecycle(
            """
            |
            |[FuJi] 发布产物已生成：
            |  dist/xiaofu.apk            $sizeMb MB
            |  dist/小福日常-v$name.apk
            |  dist/update.json           versionCode $code
            |  sha256 $sha256
            |
            |下一步：
            |  git tag v$name && git push origin v$name
            |  gh release create v$name dist/xiaofu.apk dist/update.json --title "小福日常 $name" --notes-file docs/发布说明-$name.md
            |
            """.trimMargin(),
        )
    }

    private fun String.jsonEscape(): String = buildString {
        for (ch in this@jsonEscape) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }
}

val distDir = rootProject.layout.projectDirectory.dir("dist")

tasks.register<ReleaseArtifactsTask>("releaseArtifacts") {
    group = "release"
    description = "构建 release 包，输出 dist/xiaofu.apk 与 dist/update.json"

    dependsOn("assembleRelease")

    versionCode.set(appVersionCode)
    versionName.set(appVersionName)
    repo.set(appRepo)
    minSdk.set(appMinSdk)
    changelog.set(appChangelog)
    mirrors.set(appMirrors)
    releaseNotesExists.set(rootProject.file("docs/发布说明-$appVersionName.md").isFile)
    signingReady.set(hasReleaseKey)
    apk.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    fixedApk.set(distDir.file("xiaofu.apk"))
    versionedApk.set(distDir.file("小福日常-v$appVersionName.apk"))
    manifestFile.set(distDir.file("update.json"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    // Tab 图标所需；显式声明避免经传递依赖在 runtime classpath 丢失
    implementation(libs.androidx.material.icons.core)
    debugImplementation(libs.androidx.ui.tooling)

    // Room 本地数据库
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 到期提醒（每日检查一次，09:00 触发）
    implementation(libs.androidx.work.runtime.ktx)

    // 真机 DAO 集成测试（无模拟器环境，instrumentation 测试跑在真机上）
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
