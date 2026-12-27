plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)            // all-open for @Component/@Transactional classes
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
}

kotlin {
    jvmToolchain(21)
}

// Align the Spring-managed Kotlin stdlib with the Kotlin plugin we compile with.
extra["kotlin.version"] = libs.versions.kotlin.get()

// Spring Boot 3.4.1 pins Testcontainers 1.20.4, which asks Docker for API 1.32: Docker Engine 29 (API minimum 1.44,
// current GitHub runners) refuses it, and every `disabledWithoutDocker` IT silently skipped in CI (#912).
// 1.21.4 pings API 1.44. tools/check_its_ran.py fails a CI run in which any IT is skipped again.
extra["testcontainers.version"] = "1.21.4"

dependencyManagement {
    imports {
        mavenBom("org.springframework.modulith:spring-modulith-bom:${libs.versions.springModulith.get()}")
    }
}

dependencies {
    // the pure ADR-001 domain: the charge engine and the types it exposes
    implementation(project(":charges"))
    implementation(project(":kernel"))
    implementation(project(":law"))

    // web + persistence
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // The api is a stateless OAuth2 resource server (ADR-011): it validates tokens an OIDC issuer signed, and issues none.
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")

    // module boundaries + the durable outbox (event publication registry)
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springframework.modulith:spring-modulith-starter-jdbc")

    // schema is owned by Flyway; PostgreSQL is the only supported database (ADR-006)
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    // implementation (not runtimeOnly): the jsonb converter references org.postgresql.util.PGobject
    implementation("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    // Test-only (ADR-013): generates the published contract from the controllers; the running
    // app serves no /v3/api-docs. 2.8.8 is the last release built on Spring Boot 3.4.
    testImplementation("org.springdoc:springdoc-openapi-starter-webmvc-api:2.8.8")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Tests run with sign-in switched off in so many words (ADR-011); the ones about sign-in configure an issuer of their own.
    systemProperty("domuvai.auth.mode", "off")
    // Every context starts on the local KMS (PM-SEC-010, ADR-017 §2.4), its KEKs made at test time in a key file of this
    // checkout's own, outside the repo (the local KMS refuses one inside it) and deleted before each run.
    val kms = File(System.getProperty("java.io.tmpdir"), "domuvai-test-kms-${Integer.toHexString(rootDir.path.hashCode())}")
    doFirst { kms.deleteRecursively() }
    systemProperty("domuvai.kms.local", "1")
    systemProperty("domuvai.kms.local-file", File(kms, "keys").path)
    // Every IT class has a Spring context and a database of its own, in one Postgres shared by the JVM (BUILD-03,
    // zues.app.SharedPostgres). Gradle's default 512 MB test heap ran out once the ITs really ran in CI (#912); a
    // context is reused within its own class only, so a small cache costs little.
    maxHeapSize = "2g"
    systemProperty("spring.test.context.cache.maxSize", "8")
    outputs.dir("build/openapi")   // OpenApiContractTest writes the raw spec here (ADR-013)
    // RealmFileTest reads the realm file outside this project; a change to it alone must rerun the tests (#159).
    inputs.file("../infra/keycloak/domuvai-realm.json").withPathSensitivity(PathSensitivity.RELATIVE)
}

// LAW-09 (PM-LAW-005): the impact index the law watcher reads when a statute source changes — for every rule in
// docs/rules.json, its `source` citation, the files that carry a `Rule:` tag naming it and the tests named after it.
// Generated on every build from the repo as it stands, shipped as a resource of the app, never committed or edited:
// a committed copy would conflict between any two open PRs, as docs/TRACEABILITY.md did.
val impactIndex = tasks.register("impactIndex") {
    val root = rootDir
    val rulesFile = root.resolve("docs/rules.json")
    val scanned = fileTree(root) {
        include("app/src/**/*.kt", "app/src/**/*.sql", "kernel/src/**/*.kt", "law/src/**/*.kt", "charges/src/**/*.kt",
            "web/app/**/*.ts", "web/app/**/*.tsx", "web/lib/**/*.ts", "web/lib/**/*.tsx", "web/*.ts")
        exclude("**/node_modules/**", "**/.next/**", "**/build/**")
    }
    val out = layout.buildDirectory.dir("generated/impact")
    inputs.file(rulesFile).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(scanned).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(out)
    doLast {
        val id = Regex("""PM-[A-Z]+-\d{3}""")
        val tag = Regex("""(//|/\*|\*|--|#).*Rule:""")
        val test = Regex("""fun\s+`(PM-[^`]+)`|\b(?:test|it)\(\s*(?:"(PM-[^"]+)"|'(PM-[^']+)'|`(PM-[^`]+)`)""")
        val files = sortedMapOf<String, MutableSet<String>>()
        val tests = sortedMapOf<String, MutableSet<String>>()
        scanned.files.sortedBy { it.path }.forEach { f ->
            val rel = f.relativeTo(root).invariantSeparatorsPath
            f.readLines().forEach { line ->
                test.findAll(line).forEach { m ->
                    val name = m.groupValues.drop(1).first { it.isNotEmpty() }.trim()
                    id.findAll(name).forEach { tests.getOrPut(it.value) { sortedSetOf() } += "$rel — $name" }
                }
                if (tag.containsMatchIn(line)) id.findAll(line.substringAfter("Rule:")).forEach { files.getOrPut(it.value) { sortedSetOf() } += rel }
            }
        }
        @Suppress("UNCHECKED_CAST")
        val catalogue = groovy.json.JsonSlurper().parse(rulesFile) as Map<String, Any?>
        val rules = (catalogue["rules"] as List<Map<String, Any?>>).map { r ->
            val rid = r["id"] as String
            mapOf("id" to rid, "source" to r["source"], "files" to files[rid].orEmpty().toList(), "tests" to tests[rid].orEmpty().toList())
        }
        val version = (catalogue["meta"] as Map<*, *>)["version"]
        val target = out.get().file("law/impact-index.json").asFile
        target.parentFile.mkdirs()
        target.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(mapOf("catalogue" to version, "rules" to rules))))
    }
}
sourceSets.main { resources.srcDir(impactIndex) }
