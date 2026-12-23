import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/**
 * kotlinx-datetime-zoneinfo at the catalog's `tzdb` release, built for the catalog's kotlinx-datetime. Its versions are
 * `<IANA release>-spi.<kotlinx-datetime>`, so a pair it never published fails dependency resolution.
 */
fun Project.kotlinxDatetimeZoneinfo(): String {
    val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
    val module = libs.findLibrary("kotlinx-datetime-zoneinfo").get().get().module
    val tzdb = libs.findVersion("tzdb").get().requiredVersion
    val datetime = libs.findVersion("kotlinx-datetime").get().requiredVersion
    return "${module.group}:${module.name}:$tzdb-spi.$datetime"
}
