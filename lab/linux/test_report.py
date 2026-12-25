"""Tests for the narrow, local serial-console protocol."""
import unittest
from report import summarize

BOOT = "LAB BOOT aarch64 6.12.123-0-virt"
GIT = "LAB COMMIT " + "abcde123" * 5
OK = [BOOT, GIT, "LAB ENGINE 28.3.3", "LAB RED FAIL 10000 expected=0 got=500",
      "LAB GREEN PASS 6", "LAB CLI codex-cli 0.180.0", "LAB END"]


class TestReport(unittest.TestCase):
    def test_positive(self):
        self.assertEqual(summarize("\r\n".join(OK)), "emocio-lab-v1\nlinux=pass\ngit=pass\ndocker=pass\ncodex=cli\n")

    def test_reject_host_or_truncated_run(self):
        for bad in (OK[1:], OK[:-1], OK + OK, [BOOT.replace("aarch64", "x86_64"), *OK[1:]]):
            with self.assertRaises(ValueError):
                summarize("\n".join(bad))

    def test_version_alone_is_not_a_container_test(self):
        for i in (2, 3, 4):
            self.assertNotIn("docker=pass", summarize("\n".join(OK[:i] + OK[i+1:])))

    def test_server_requires_cli_and_signed_out_handshake(self):
        rpc = "LAB RPC initialized signed-out"
        self.assertIn("codex=server", summarize("\n".join(OK[:-1] + [rpc, OK[-1]])))
        self.assertIn("codex=cli", summarize("\n".join(OK[:-1] + ["LAB RPC_FAILED", OK[-1]])))
        with self.assertRaises(ValueError):
            summarize("\n".join([BOOT, rpc, "LAB END"]))

    def test_missing_commit_and_cli(self):
        out = summarize("\n".join([BOOT, "LAB GIT_FAILED", "LAB CLI_FAILED", "LAB END"]))
        self.assertIn("git=failed", out)
        self.assertIn("docker=untested", out)
        self.assertIn("codex=failed", out)

    def test_reject_contradictory_or_reordered_evidence(self):
        for bad in (OK[:-1] + ["LAB DOCKER_FAILED", OK[-1]],
                    OK[:2] + OK[2:5][::-1] + OK[5:],
                    OK + [GIT], OK[:1] + [GIT] + OK[1:]):
            with self.assertRaises(ValueError):
                summarize("\n".join(bad))

    def test_failure_after_engine(self):
        out = summarize("\n".join(OK[:3] + ["LAB DOCKER_FAILED", OK[-1]]))
        self.assertIn("docker=failed", out)

    def test_reject_injected_string(self):
        out = summarize("\n".join([BOOT, "diagnostic " + GIT, "LAB END"]))
        self.assertNotIn("git=pass", out)
        self.assertNotIn("diagnostic", out)


if __name__ == "__main__":
    unittest.main()
