package dev.emocio

import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

internal data class UpdateAsset(val name: String, val url: String, val digest: String, val size: Long) {
    val version get() = name.removePrefix("Emocio-").removeSuffix(".apk")
}

internal data class UpdateRelease(val tag: String, val draft: Boolean, val assets: List<UpdateAsset>)
internal data class UpdateIdentity(val name: String, val version: String, val code: Long, val signer: String,
                                   val minSdk: Int, val debug: Boolean)

internal object AppUpdatePolicy {
    fun eligible(debug: Boolean, selfService: Boolean, lab: Boolean, sdk: Int, abi: String?): Boolean =
        !debug && selfService && !lab && sdk in 34..36 && abi == "arm64-v8a"

    // Use wall time across reboots. Rebase the saved attempt if the user reset the clock.
    fun due(enabled: Boolean, lastAttempt: Long, now: Long): Boolean =
        enabled && (lastAttempt <= 0 || lastAttempt > now || now - lastAttempt >= 86_400_000L)

    private const val REPO = "Parsa-29/emocio"
    const val RELEASES = "https://api.github.com/repos/$REPO/releases?per_page=100"
    private const val NUMBER = "(0|[1-9][0-9]{0,8})"
    private val pattern = Regex("""$NUMBER\.$NUMBER\.$NUMBER(?:-(alpha|beta|rc)\.$NUMBER)?""")

    // Compare numeric components, including prerelease counters, independently of GitHub's listing order.
    private data class Version(val major: Int, val minor: Int, val patch: Int, val stage: Int, val build: Int)
        : Comparable<Version> {
        override fun compareTo(other: Version) = compareValuesBy(this, other,
            Version::major, Version::minor, Version::patch, Version::stage, Version::build)
    }

    private fun parse(version: String): Version? {
        val parts = pattern.matchEntire(version)?.groupValues ?: return null
        return Version(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(),
            listOf("alpha", "beta", "rc", "").indexOf(parts[4]), parts[5].toIntOrNull() ?: 0)
    }

    fun latest(installed: String, releases: List<UpdateRelease>): UpdateAsset? {
        val current = requireNotNull(parse(installed))
        val newest = releases.mapNotNull { release ->
            if (release.draft || !release.tag.startsWith('v')) return@mapNotNull null
            val version = release.tag.drop(1)
            val rank = parse(version) ?: return@mapNotNull null
            if (rank <= current) return@mapNotNull null
            val matches = release.assets.filter { it.name == "Emocio-$version.apk" }
            if (matches.isEmpty()) return@mapNotNull null
            rank to requireNotNull(matches.singleOrNull())
        }.maxByOrNull { it.first }?.second ?: return null
        require(newest.url == "https://github.com/$REPO/releases/download/v${newest.version}/${newest.name}")
        require(newest.digest.matches(Regex("sha256:[a-f0-9]{64}")))
        require(newest.size in 1..128L * 1024 * 1024)
        return newest
    }

    fun cdn(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && uri.rawAuthority == "release-assets.githubusercontent.com" &&
            uri.rawFragment == null && uri.rawPath.startsWith("/github-production-release-asset/") &&
            uri.normalize().rawPath == uri.rawPath
    }.getOrDefault(false)

    fun copyVerified(asset: UpdateAsset, input: InputStream, out: OutputStream) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            check(!Thread.currentThread().isInterrupted)
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= asset.size)
            hash.update(buffer, 0, count)
            out.write(buffer, 0, count)
        }
        require(total == asset.size && "sha256:" + hash.digest().joinToString("") { "%02x".format(it) } == asset.digest)
    }

    fun accept(installed: UpdateIdentity, candidate: UpdateIdentity, asset: UpdateAsset, sdk: Int): Boolean =
        installed.name == "dev.emocio" && candidate.name == installed.name &&
            !installed.debug && !candidate.debug && candidate.minSdk <= sdk &&
            installed.signer.isNotEmpty() && candidate.signer == installed.signer &&
            candidate.code > installed.code && candidate.version == asset.version &&
            requireNotNull(parse(candidate.version)) > requireNotNull(parse(installed.version))
}
