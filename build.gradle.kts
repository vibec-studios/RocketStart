plugins {
    id("dev.kikugie.loom-back-compat")
}

version = "${property("mod.version")}+${sc.current.version}"
group = property("mod.group") as String
base.archivesName = property("mod.name") as String

val javaVersion = if (sc.current.parsed >= "26.1") 25 else 21

dependencies {
    minecraft("com.mojang:minecraft:${sc.current.version}")
    loomx.applyMojangMappings()
    modImplementation("net.fabricmc:fabric-loader:${property("deps.fabric_loader")}")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(javaVersion))
    withSourcesJar()
}

loom {
    fabricModJsonPath = rootProject.file("src/main/resources/fabric.mod.json")
    runConfigs.all {
        preferGradleTask = true
        runDirectory = rootProject.file("run").resolve(sc.current.version)
    }
}

tasks {
    processResources {
        val properties = mapOf(
            "version" to project.version,
            "minecraft" to sc.properties.get<String>("mod.mc_compat"),
            "java" to javaVersion,
        )
        inputs.properties(properties)
        filesMatching(listOf("fabric.mod.json", "rocketstart.mixins.json")) { expand(properties) }
    }

    withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(javaVersion)
    }

    withType<Jar>().configureEach {
        from(rootProject.file("LICENSE.txt")) { rename { "LICENSE-rocketstart.txt" } }
    }

    test {
        useJUnitPlatform()
    }

    register<Copy>("buildAndCollect") {
        group = "build"
        from(loomx.modJar.flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.dir("libs/${project.property("mod.version")}"))
    }
}
