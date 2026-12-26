package conventions

import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/** Holds no state: benchmark tasks use it so that only one of them runs at a time. */
abstract class BenchmarkLock : BuildService<BuildServiceParameters.None>
