#!/usr/bin/env python3
"""Offline checks for the app runtime inventory and OSV response handling."""

import importlib.util
import json
import pathlib
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("audit", pathlib.Path(__file__).with_name("audit-runtime-dependencies.py"))
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


class RuntimeDependencyAuditTest(unittest.TestCase):
    def test_production_lock_excludes_retired_libraries_and_test_helpers(self):
        lock = pathlib.Path(__file__).resolve().parents[1] / "app" / "gradle.lockfile"
        runtime = {item.rsplit(":", 1)[0] for item in audit.runtime_coordinates(lock.read_text())}
        # Local Maven coordinates bypass OSV. Check the complete runtime before filtering.
        unwanted = {
            "jp.co.soramitsu:android-foundation",
            "jp.co.soramitsu.xnetworking:lib-android",
            "com.goterl:lazysodium-android",
            "net.java.dev.jna:jna",
            "androidx.graphics:graphics-path",
            "androidx.compose.ui:ui-tooling",
            "androidx.compose.ui:ui-tooling-android",
            "junit:junit",
            "org.mockito:mockito-core",
            "io.mockk:mockk",
            "io.mockk:mockk-jvm",
            "org.jetbrains.kotlinx:kotlinx-coroutines-test",
            "org.jetbrains.kotlinx:kotlinx-coroutines-test-jvm",
        }
        self.assertEqual(runtime & unwanted, set())

    def test_all_locks_include_processors_once_but_never_send_local_coordinates(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            for module in ("app", "common"):
                (root / module).mkdir()
                (root / module / "gradle.lockfile").write_text(
                    "example:processor:2=kspProductionReleaseKotlinProcessorClasspath\n"
                    "jp.co.soramitsu:private:1=productionReleaseRuntimeClasspath\n"
                    "jp.co.soramitsu.other:private:1=productionReleaseCompileClasspath\n"
                    "androidx.test:fork:1.0-sora.1=productionReleaseCompileClasspath\n"
                    "empty=productionReleaseAnnotationProcessor\n"
                )
            output = root / "report.json"
            with patch.object(audit, "__file__", str(root / "scripts/audit.py")), patch.object(
                audit.sys, "argv", ["audit", "--all-locks", "--output", str(output)]
            ), patch.object(audit, "request_json", return_value={"results": [{"vulns": [{"id": "A"}]}]}) as request:
                self.assertEqual(audit.main(), 1)
            request.assert_called_once_with("querybatch", {"queries": [
                {"package": {"ecosystem": "Maven", "name": "example:processor"}, "version": "2"}
            ]})
            report = json.loads(output.read_text())
            self.assertEqual(report["coordinateCount"], 1)
            self.assertEqual(len(report["excludedLocalCoordinates"]), 3)
            self.assertEqual(set(report["lockSha256ByModule"]), {"app", "common"})

    def test_local_only_and_malformed_locks_fail_before_query(self):
        with tempfile.TemporaryDirectory() as directory:
            lock, output = pathlib.Path(directory) / "lock", pathlib.Path(directory) / "report.json"
            for line in ["jp.co.soramitsu:private:1", "g:a:", "g:a:1:extra", " bad:a:1"]:
                lock.write_text(line + "=productionReleaseRuntimeClasspath\n")
                with self.subTest(line=line), patch.object(audit.sys, "argv", [
                    "audit", "--lock", str(lock), "--output", str(output)
                ]), patch.object(audit, "request_json") as request, self.assertRaises(ValueError):
                    audit.main()
                request.assert_not_called()
                self.assertFalse(output.exists())

    def test_runtime_scope_and_deduplication(self):
        self.assertEqual(audit.runtime_coordinates(
            "g:a:1=productionReleaseRuntimeClasspath\n"
            "g:a:1=productionReleaseRuntimeClasspath,productionReleaseCompileClasspath\n"
            "g:test:2=productionReleaseUnitTestRuntimeClasspath\n"
        ), ["g:a:1"])

    def test_empty_inventory_rejected(self):
        with self.assertRaises(ValueError):
            audit.runtime_coordinates("g:a:1=developDebugRuntimeClasspath\n")

    def test_empty_result_is_valid(self):
        self.assertEqual(audit.advisory_ids({}, {}), [])

    def test_error_or_malformed_results_rejected(self):
        for result in [None, [], {"error": "unavailable"}, {"error": None},
                       {"vulns": None}, {"vulns": {}}, {"vulns": [None]},
                       {"vulns": [{}]}, {"vulns": [{"id": 1}]},
                       {"vulns": [{"id": " "}]}, {"next_page_token": None}]:
            with self.subTest(result=result), self.assertRaises(ValueError):
                audit.advisory_ids({}, result)

    def test_pagination_is_deduplicated(self):
        with patch.object(audit, "request_json", return_value={"vulns": [{"id": "B"}, {"id": "A"}]}) as request:
            self.assertEqual(audit.advisory_ids({"version": "1"}, {
                "vulns": [{"id": "A"}], "next_page_token": "next"
            }), ["A", "B"])
            request.assert_called_once_with("query", {"version": "1", "page_token": "next"})

    def test_paginated_error_rejected(self):
        with patch.object(audit, "request_json", return_value={"error": "unavailable"}), self.assertRaises(ValueError):
            audit.advisory_ids({}, {"next_page_token": "next"})

    def test_repeated_token_rejected(self):
        with patch.object(audit, "request_json", return_value={"next_page_token": "next"}) as request:
            with self.assertRaises(ValueError):
                audit.advisory_ids({}, {"next_page_token": "next"})
            self.assertEqual(request.call_count, 1)

    def test_malformed_batch_does_not_write_report(self):
        with tempfile.TemporaryDirectory() as directory:
            lock, output = pathlib.Path(directory) / "lock", pathlib.Path(directory) / "report.json"
            lock.write_text("g:a:1=productionReleaseRuntimeClasspath\n")
            for response in [None, {"error": "unavailable"}, {}, {"results": {}},
                             {"results": []}, {"results": [{"error": "failed"}]}]:
                with self.subTest(response=response), patch.object(audit.sys, "argv", [
                    "audit", "--lock", str(lock), "--output", str(output)
                ]), patch.object(audit, "request_json", return_value=response), self.assertRaises(ValueError):
                    audit.main()
                self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
