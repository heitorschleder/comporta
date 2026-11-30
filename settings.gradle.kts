plugins {
    // Downloads a JDK 21 for the toolchain when the machine does not have one.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "comporta"

include("core")
include("spring")
include("sample")
