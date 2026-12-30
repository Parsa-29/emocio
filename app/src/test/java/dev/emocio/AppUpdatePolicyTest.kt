package dev.emocio

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class AppUpdatePolicyTest {
    private val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private fun release(version: String): UpdateRelease {
        val name = "Emocio-$version.apk"
        val tag = "v$version"
        val url = "https://github.com/Parsa-29/emocio/releases/download/$tag/$name"
        return UpdateRelease(tag, false, listOf(UpdateAsset(name, url, digest, 3)))
    }
    private val beta = release("0.1.0-beta.10")
    private val apk = beta.assets.single()
    private fun latest(vararg rows: UpdateRelease) = AppUpdatePolicy.latest("0.1.0-beta.2", rows.toList())

    @Test fun comparesNumericPrereleasesAndStableVersionsWithoutDraftsOrSourceOnlyReleases() {
        assertNull(latest(release("0.1.0-beta.1"), release("0.1.0-beta.2")))
        assertEquals(apk, latest(release("0.1.0-beta.9"), beta, release("0.2.0").copy(draft = true),
            release("0.3.0").copy(assets = emptyList()), release("1.0.0-alpha.bad")))
        assertEquals(release("0.1.0").assets.single(), latest(release("0.1.0"), beta, release("0.1.0-rc.1")))
        assertEquals(release("0.1.0-rc.1").assets.single(), latest(beta, release("0.1.0-rc.1")))
        assertNull(AppUpdatePolicy.latest("0.1.0", listOf(beta)))
    }

    @Test fun refusesUntrustedDownloadLinksInvalidDigestsAndAmbiguousReleases() {
        for (bad in listOf(apk.copy(url = apk.url.replace("Parsa-29", "other")),
            apk.copy(url = apk.url + "?redirect=1"), apk.copy(url = apk.url.replace("https:", "http:")),
            apk.copy(digest = ""), apk.copy(digest = "sha256:1234"), apk.copy(size = 0),
            apk.copy(size = Long.MAX_VALUE))) {
            assertThrows(IllegalArgumentException::class.java) { latest(beta.copy(assets = listOf(bad))) }
        }
        assertThrows(IllegalArgumentException::class.java) { latest(beta.copy(assets = listOf(apk, apk))) }
        assertNull(latest(beta.copy(assets = listOf(apk.copy(name = "debug.apk")))))
    }

    @Test fun onlyAllowsGithubReleaseCdnWithoutCredentialsOrAlternatePorts() {
        val good = "https://release-assets.githubusercontent.com/github-production-release-asset/123/file?sig=example"
        assertTrue(AppUpdatePolicy.cdn(good))
        for (bad in listOf(good.replace("https", "http"), good.replace(".com/", ".com.example/"),
            good.replace(".com/", ".com:8443/"), good.replace("//", "//user@"), good + "#fragment",
            good.replace("github-production-release-asset", "other"))) assertFalse(AppUpdatePolicy.cdn(bad))
    }

    @Test fun checksExactByteCountAndDigestBeforeAcceptingAnApk() {
        val out = ByteArrayOutputStream()
        AppUpdatePolicy.copyVerified(apk, "abc".byteInputStream(), out)
        assertEquals("abc", out.toString("UTF-8"))
        for (bad in listOf("abd", "ab", "abcd")) {
            assertThrows(IllegalArgumentException::class.java) {
                AppUpdatePolicy.copyVerified(apk, bad.byteInputStream(), ByteArrayOutputStream())
            }
        }
    }

    @Test fun requiresExactAppCertificatePackageAndNewerBuildMatchingReleaseVersion() {
        val installed = UpdateIdentity("dev.emocio", "0.1.0-beta.2", 3, "cert", 26, false)
        val next = installed.copy(version = "0.1.0-beta.10", code = 4)
        assertTrue(AppUpdatePolicy.accept(installed, next, apk, 36))
        for (bad in listOf(next.copy(name = "dev.emocio.other"), next.copy(version = "0.1.0"),
            next.copy(code = 3), next.copy(code = 2), next.copy(signer = ""), next.copy(signer = "other"),
            next.copy(minSdk = 37), next.copy(debug = true))) {
            assertFalse(AppUpdatePolicy.accept(installed, bad, apk, 36))
        }
        assertFalse(AppUpdatePolicy.accept(installed.copy(debug = true), next, apk, 36))
    }

    @Test fun automaticChecksRequireOptInAndLimitAttemptsEvenWhenTheClockChanges() {
        val day = 86_400_000L
        val now = 9 * day
        assertFalse(AppUpdatePolicy.due(false, 0, now))
        assertTrue(AppUpdatePolicy.due(true, 0, now))
        assertFalse(AppUpdatePolicy.due(true, now, now))
        assertFalse(AppUpdatePolicy.due(true, now - day + 1, now))
        assertTrue(AppUpdatePolicy.due(true, now - day, now))
        assertTrue(AppUpdatePolicy.due(true, now + day, now))
    }

    @Test fun onlyCompatibleSelfServiceReleasesCanOfferAnAutomaticUpdate() {
        fun allowed(debug: Boolean = false, self: Boolean = true, lab: Boolean = false,
                    sdk: Int = 34, abi: String? = "arm64-v8a") =
            AppUpdatePolicy.eligible(debug, self, lab, sdk, abi)
        assertTrue(allowed())
        assertTrue(allowed(sdk = 36))
        assertFalse(allowed(debug = true))
        assertFalse(allowed(self = false))
        assertFalse(allowed(lab = true))
        assertFalse(allowed(sdk = 33))
        assertFalse(allowed(sdk = 37))
        assertFalse(allowed(abi = null))
        assertFalse(allowed(abi = "x86_64"))
    }
}
