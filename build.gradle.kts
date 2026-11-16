plugins {
    kotlin("jvm") version "2.0.21"
}

group = "dev.kn.economies"
version = "1.0.7"

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
}

dependencies {
    implementation("dev.kn:kn-core:1.0.0")
    compileOnly("org.spigotmc:spigot-api:1.20.1-R0.1-SNAPSHOT")
    compileOnly(files("../SERVER/plugins/Vault (1).jar"))
    compileOnly(files("../SERVER/plugins/PlaceholderAPI-2.11.5.jar"))
    implementation("net.kyori:adventure-text-minimessage:4.14.0")
    implementation("net.kyori:adventure-text-serializer-legacy:4.14.0")
    implementation("com.mysql:mysql-connector-j:8.4.0")
}

kotlin { jvmToolchain(17) }

tasks.processResources {
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") { expand("version" to project.version) }
}

tasks.jar {
    archiveBaseName.set("kn-economies")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
}



