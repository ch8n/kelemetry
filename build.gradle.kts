import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

plugins {
    kotlin("jvm") version "2.1.21" apply false
    kotlin("multiplatform") version "2.1.21" apply false
    kotlin("plugin.serialization") version "2.1.21" apply false
    kotlin("plugin.compose") version "2.1.21" apply false
    id("org.jetbrains.compose") version "1.8.0" apply false
}

allprojects {
    group = "io.kelemetry"
    version = (findProperty("releaseVersion") as String?)?.removePrefix("v")
        ?: System.getenv("VERSION")?.removePrefix("v")
        ?: "0.1.0"
}

tasks.register("release") {
    group = "publishing"
    description = "Runs tests, updates CHANGELOG.md, tags & pushes v<version>, creates GitHub Release, and logs release event to Kelemetry dashboard."
    dependsOn(":kelemetry-core:test")

    val releaseVersion = project.version.toString()
    val tag = "v$releaseVersion"
    val dashboardUrl = (findProperty("kelemetryUrl") as String?)
        ?: System.getenv("KELEMETRY_URL")
        ?: "http://127.0.0.1:8790"
    val repoRoot = rootDir

    doLast {
        fun exec(vararg cmd: String, allowFailure: Boolean = false): String {
            val proc = ProcessBuilder(*cmd)
                .directory(repoRoot)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            if (code != 0 && !allowFailure) {
                throw GradleException("Command failed ($code): ${cmd.joinToString(" ")}\n$out")
            }
            return out
        }

        // 1. Generate changelog notes since last tag (excluding this tag if re-running)
        val prevTag = exec("git", "tag", "--sort=-creatordate", allowFailure = true)
            .lines()
            .firstOrNull { it.isNotBlank() && it != tag }
        val logRange = if (prevTag != null) "$prevTag..HEAD" else "HEAD"
        val commits = exec("git", "log", logRange, "--pretty=format:- %s (%h)", allowFailure = true)
            .ifBlank { "- Initial release" }

        val dateFmt = SimpleDateFormat("yyyy-MM-dd").apply { timeZone = TimeZone.getTimeZone("UTC") }
        val section = buildString {
            appendLine("## $tag (${dateFmt.format(Date())})")
            appendLine()
            appendLine(commits)
            appendLine()
        }

        // 2. Update CHANGELOG.md
        val changelogFile = File(repoRoot, "CHANGELOG.md")
        val existing = if (changelogFile.exists()) changelogFile.readText() else "# Changelog\n\n"
        if (!existing.contains("## $tag ")) {
            val header = "# Changelog\n\n"
            val rest = existing.removePrefix(header).removePrefix("# Changelog\n")
            changelogFile.writeText(header + section + rest.trimStart() + "\n")
            exec("git", "add", "CHANGELOG.md")
            val hasStaged = exec("git", "diff", "--cached", "--name-only", allowFailure = true).isNotBlank()
            if (hasStaged) {
                exec("git", "commit", "-m", "chore(release): $tag changelog")
                exec("git", "push", "origin", "main")
            }
        }

        // 3. Create / push git tag
        val existingTag = exec("git", "tag", "-l", tag, allowFailure = true)
        if (existingTag.isBlank()) {
            exec("git", "tag", "-a", tag, "-m", "Release $tag")
            exec("git", "push", "origin", tag)
        }

        // 4. Create or update GitHub Release with changelog notes
        val releaseExists = exec("gh", "release", "view", tag, allowFailure = true)
        val notesFile = File.createTempFile("kelemetry-notes-", ".md").apply {
            writeText(section)
            deleteOnExit()
        }
        if (releaseExists.startsWith("release not found", ignoreCase = true) || releaseExists.contains("not found", ignoreCase = true)) {
            exec("gh", "release", "create", tag, "--title", "Kelemetry $tag", "--notes-file", notesFile.absolutePath)
            logger.lifecycle("Created GitHub Release $tag")
        } else {
            exec("gh", "release", "edit", tag, "--title", "Kelemetry $tag", "--notes-file", notesFile.absolutePath)
            logger.lifecycle("Updated GitHub Release $tag")
        }

        // 5. Log release telemetry event into live Kelemetry dashboard (best-effort)
        try {
            val escapedNotes = commits.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " | ")
            val payload = """
                {
                  "traceId": "release-$tag",
                  "sessionId": "gradle-release",
                  "type": "CUSTOM",
                  "name": "release:publish $tag",
                  "level": "INFO",
                  "status": "OK",
                  "durationMs": 0,
                  "attributes": {
                    "version": "$releaseVersion",
                    "tag": "$tag",
                    "artifact": "io.kelemetry:kelemetry-core:$releaseVersion",
                    "repo": "ch8n/kelemetry",
                    "notes": "$escapedNotes"
                  }
                }
            """.trimIndent()
            val conn = URL("$dashboardUrl/api/events").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 2000
            conn.readTimeout = 2000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(payload.toByteArray()) }
            logger.lifecycle("Logged release $tag to Kelemetry dashboard ($dashboardUrl) -> HTTP ${conn.responseCode}")
        } catch (e: Exception) {
            logger.lifecycle("Skipped dashboard log (not reachable at $dashboardUrl): ${e.message}")
        }
    }
}
