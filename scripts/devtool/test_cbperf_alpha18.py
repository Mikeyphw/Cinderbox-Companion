import pathlib
import unittest

MOD = pathlib.Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"

class Alpha18ThreadContracts(unittest.TestCase):
    def setUp(self):
        self.scheduler = (MOD / "SvoSerializerWarmup.cs").read_text()

    def test_tick_is_only_a_cancellation_gate(self):
        tick = self.scheduler.split("private void Tick(", 1)[1].split("private void UnsubscribeTick", 1)[0]
        for forbidden in ("DiscoverStep", "PrepareSpeculative", "InstallCandidate", "BuildWorker", "GetTypes", "GetMethodBody"):
            self.assertNotIn(forbidden, tick)
        self.assertIn("lane.Cancel()", tick)
        self.assertIn("UnsubscribeTick()", tick)

    def test_worker_never_patches_or_reads_game_state(self):
        work = self.scheduler.split("private void Work(", 1)[1].split("internal object Report()", 1)[0]
        for forbidden in ("InstallCandidate", "Context.", "gameMode()", "Game1.", "Harmony."):
            self.assertNotIn(forbidden, work)
        for required in ("DiscoverStep", "BuildWorker", "generated.Candidate", "PrepareSpeculative", "token.IsCancellationRequested", "budget.Observe"):
            self.assertIn(required, work)

    def test_main_thread_publication_and_gate_lifetime(self):
        second = self.scheduler.split("private void OnSecond(", 1)[1].split("private static bool SerializerAssembly", 1)[0]
        self.assertLess(second.index("if (!AtTitle())"), second.index("InstallCandidate"))
        self.assertLess(second.index("if (lane.Busy)"), second.index("InstallCandidate"))
        self.assertIn("if (!lane.TryStart(Work)) UnsubscribeTick()", second)
        self.assertIn("patchCircuit,1", second)
        self.assertIn("AssemblyLoad -= AssemblyLoaded", self.scheduler)
        self.assertIn("OneSecondUpdateTicked -= OnSecond", self.scheduler)
        self.assertIn("lane.Dispose()", self.scheduler)

    def test_load_and_independent_configuration(self):
        runtime = (MOD / "SvoRuntime.cs").read_text()
        self.assertIn("serializerWarmup?.SuspendForLoad()", runtime)
        self.assertIn("OneSecondUpdateTicked -= OnSecond", runtime)
        self.assertIn("SerializerWarmupEnabled", (MOD / "PerformanceConfig.cs").read_text())
        self.assertIn("SerializerWarmupEnabled", (MOD / "PerformanceMenu.cs").read_text())
