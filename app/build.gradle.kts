import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("org.fcitx.fcitx5.android.app-convention")
    id("org.fcitx.fcitx5.android.native-app-convention")
    id("org.fcitx.fcitx5.android.build-metadata")
    id("org.fcitx.fcitx5.android.data-descriptor")
    id("org.fcitx.fcitx5.android.fcitx-component")
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.fcitx.fcitx5.android"

    defaultConfig {
        // Ifboard: a separate app id, can live next to the official Fcitx5
        applicationId = "io.github.wlaina.ifboard"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                targets(
                    // jni
                    "native-lib", "ifbhw",
                    // copy fcitx5 built-in addon libraries
                    "copy-fcitx5-modules",
                    // android specific modules
                    "androidfrontend",
                    "androidkeyboard",
                    "androidnotification"
                )
            }
        }
    }

    buildFeatures {
        viewBinding = true
        resValues = true
    }

    buildTypes {
        release {
            resValue("string", "app_name", "@string/app_name_release")
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round")
            proguardFile("proguard-rules.pro")
        }
        debug {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher_debug")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round_debug")
            resValue("string", "app_name", "@string/app_name_debug")
        }
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
    }
}

fcitxComponent {
    includeLibs = listOf(
        "fcitx5",
        "fcitx5-lua",
        "libime",
        "fcitx5-chinese-addons"
    )
    // exclude (delete immediately after install) tables that nobody would use
    excludeFiles = listOf("cangjie", "erbi", "qxm", "wanfeng").map {
        "usr/share/fcitx5/inputmethod/$it.conf"
    } + listOf("db", "wbpy", "wbx", "zrm").map {
        // Ifboard: 自带拼音和五笔的数据改成按需下载（ifboard/FcitxChineseData.kt）
        "usr/share/fcitx5/table/$it.main.dict"
    } + listOf("extb.dict", "sc.dict", "zh_CN.lm", "zh_CN.lm.predict").map { "usr/share/libime/$it" }
    installPrebuiltAssets = true
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Ifboard: kotpass 0.13.0 fat jar 内嵌了 5 个与 commons-compress 传递依赖 commons-lang3 同名的类，
// 不能简单排除外部 commons-lang3（tar 解压仍需 SystemProperties），故在构建期从官方 jar 剔除这 5 个重复类。
// 仓库不提交二改二进制；先校验 Maven Central 官方 jar 的 SHA-256，许可证见 app/licenses/libraries/kotpass.json。
val kotpassUpstream = configurations.create("kotpassUpstream") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies.add("kotpassUpstream", libs.kotpass.get())
val stripKotpassTask = tasks.register("stripKotpassDuplicateClasses") {
    val duplicateEntries = setOf(
        "org/apache/commons/lang3/ArrayUtils.class",
        "org/apache/commons/lang3/ClassUtils.class",
        "org/apache/commons/lang3/ObjectUtils.class",
        "org/apache/commons/lang3/ObjectUtils\$Null.class",
        "org/apache/commons/lang3/StringEscapeUtils.class"
    )
    val officialSha256 = "3a010e5d24933ca01c130def73ac57b24ce77eef3d9d89caf1c497a6407f24ac"
    val outputJar = layout.buildDirectory.file("generated/kotpass/kotpass-0.13.0.jar")
    inputs.files(kotpassUpstream)
    outputs.file(outputJar)
    doLast {
        val upstreamJar = kotpassUpstream.files.single()
        val digest = MessageDigest.getInstance("SHA-256").digest(upstreamJar.readBytes())
        val actualSha = digest.joinToString("") { "%02x".format(it) }
        check(actualSha == officialSha256) {
            "Unexpected kotpass SHA-256: $actualSha (expected $officialSha256)"
        }
        val outFile = outputJar.get().asFile
        outFile.parentFile.mkdirs()
        ZipFile(upstreamJar).use { zip ->
            ZipOutputStream(outFile.outputStream().buffered()).use { out ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    val isSignatureFile = name.startsWith("META-INF/") &&
                        (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA"))
                    if (name in duplicateEntries || isSignatureFile || entry.isDirectory) continue
                    out.putNextEntry(ZipEntry(name))
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
    }
}
val strippedKotpassFiles = files(layout.buildDirectory.file("generated/kotpass/kotpass-0.13.0.jar")).builtBy(stripKotpassTask)

dependencies {
    ksp(project(":codegen"))
    implementation(project(":lib:fcitx5"))
    implementation(project(":lib:fcitx5-lua"))
    implementation(project(":lib:libime"))
    implementation(project(":lib:fcitx5-chinese-addons"))
    implementation(project(":lib:common"))
    // 离线语音识别（k2-fsa/sherpa-onnx，Apache-2.0）；由 ifboard/fetch-sherpa-onnx.sh 下载并校验
    implementation(files("libs/sherpa-onnx-2.0.1.aar"))
    // 解压离线语音模型（.tar.bz2）
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.autofill)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.livedata)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.paging)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.recyclerview)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.startup)
    implementation(libs.androidx.viewpager2)
    implementation(libs.material)
    // Ifboard: access BackgroundBlurDrawable for the liquid glass keyboard background
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    // Ifboard: WebDAV sync and GitHub update check
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Ifboard: 键盘内只读加载 WebDAV .kdbx（MIT，内置密码学实现，不依赖 GPL 的 KeepassLib）
    implementation(strippedKotpassFiles)
    implementation("com.squareup.okio:okio-jvm:3.15.0")
    implementation(libs.arrow.core)
    implementation(libs.arrow.functions)
    implementation(libs.imagecropper)
    implementation(libs.flexbox)
    implementation(libs.dependency)
    implementation(libs.timber)
    implementation(libs.splitties.bitflags)
    implementation(libs.splitties.dimensions)
    implementation(libs.splitties.resources)
    implementation(libs.splitties.views.dsl)
    implementation(libs.splitties.views.dsl.appcompat)
    implementation(libs.splitties.views.dsl.constraintlayout)
    implementation(libs.splitties.views.dsl.coordinatorlayout)
    implementation(libs.splitties.views.dsl.recyclerview)
    implementation(libs.splitties.views.recyclerview)
    implementation(libs.aboutlibraries.core)
    testImplementation(libs.junit)
    // android.jar 里的 org.json 只有空壳，单测要真的
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.lifecycle.testing)
    androidTestImplementation(libs.junit)
}

configurations {
    all {
        // remove Baseline Profile Installer or whatever it is...
        exclude(group = "androidx.profileinstaller", module = "profileinstaller")
        // remove unwanted splitties libraries...
        exclude(group = "com.louiscad.splitties", module = "splitties-appctx")
        exclude(group = "com.louiscad.splitties", module = "splitties-systemservices")
    }
}
