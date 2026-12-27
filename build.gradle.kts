import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import com.ncorti.ktfmt.gradle.tasks.KtfmtCheckTask
import com.ncorti.ktfmt.gradle.tasks.KtfmtFormatTask

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlinxSerialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ktfmt)
}

ktfmt { kotlinLangStyle() }

fun KtfmtBaseTask.useRepoKotlinSources() {
    source = fileTree(rootDir)
    include(
        "app/src/**/*.kt",
        "app/build.gradle.kts",
        "qa/dns/build.gradle.kts",
        "*.gradle.kts",
        "xray/*.gradle.kts",
        "gradle/*.gradle.kts",
    )
}

tasks.register<KtfmtFormatTask>("format") {
    description = "Format Kotlin sources with the same scope as formatCheck."
    useRepoKotlinSources()
}

tasks.register<KtfmtCheckTask>("formatCheck") {
    description = "Fail if Kotlin sources would change under ./gradlew format."
    useRepoKotlinSources()
}
