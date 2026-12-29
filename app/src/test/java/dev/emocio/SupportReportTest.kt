package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class SupportReportTest {
    @Test fun exportContainsOnlyTheReviewedFieldsEvenForHostileInput() {
        val secret = "UNSAFE\nhttps://host/private?token=secret"
        val report = setupReport().let { it.copy(release = secret, architecture = secret,
            target = it.target.copy(abi = secret)) }
        val state = LocalState(LocalPhase.FAILED, detail = "download $secret",
            agent = AgentState(code = secret, commit = secret), remoteOrigin = secret, sealedAddress = secret)
        val output = SupportReport.text(report, state, installed = false)
        assertEquals("""
            Emocio ${BuildConfig.VERSION_NAME}
            device=phone
            api=34
            abi=other
            pagesKiB=4
            availableRamMiB=1536
            freeStorageMiB=2700
            setup=ABI
            phase=FAILED
            issue=UNKNOWN
        """.trimIndent(), output)
    }

    @Test fun anExistingDiskDoesNotUseTheFreshInstallEstimate() {
        val report = setupReport().let { it.copy(virtual = true, free = null, available = null,
            target = it.target.copy(virtual = true, sdk = 36)) }
        val output = SupportReport.text(report, LocalState(LocalPhase.IDLE, detail = "memory"), installed = true)
        for (field in listOf("device=emulator", "freeStorageMiB=unknown", "availableRamMiB=unknown",
            "setup=installed", "issue=NONE")) assertTrue(output.lines().contains(field))
    }

    @Test fun deniedAccessHasItsOwnRecoveryInsteadOfARetryInstruction() {
        val denied = LocalState(LocalPhase.FAILED, detail = "access")
        assertTrue(SupportReport.text(setupReport(), denied, false).endsWith("issue=ACCESS"))
        assertNotEquals(SupportReport.failureMessage(denied), SupportReport.failureMessage(denied.copy(detail = "download")))
    }

    @Test fun onlyKnownFailureCodesSelectSpecificRecoverySteps() {
        for ((code, advice) in mapOf("download" to R.string.installer_download, "catalog" to R.string.installer_catalog,
            "integrity" to R.string.installer_integrity, "storage" to R.string.installer_storage,
            "setup" to R.string.onboard_error, "memory" to R.string.check_low)) {
            val state = LocalState(LocalPhase.FAILED, detail = code)
            assertEquals(advice, SupportReport.failureMessage(state))
            assertTrue(SupportReport.text(setupReport(), state, false).endsWith("issue=" + code.uppercase()))
        }
        val failure = LocalState(LocalPhase.FAILED, detail = "raw untrusted output")
        assertTrue(SupportReport.text(setupReport(), failure.copy(phase = LocalPhase.NO_SPACE), false)
            .endsWith("issue=NO_SPACE"))
        assertNotEquals(SupportReport.failureMessage(failure), SupportReport.failureMessage(failure.copy(detail = "Timeout")))
    }
}
