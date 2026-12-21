package kr.logiswitch.engine

/**
 * Target device entry for multi-device group switching.
 */
data class GroupDeviceTarget(
    val id: String,
    val displayName: String,
    val deviceIndex: Int = HidppPacket.DIRECT_DEVICE_INDEX,
    val sessionFactory: () -> Result<HidppSession>
)

/**
 * Per-device switch result inside a group switch batch.
 */
data class DeviceSwitchResult(
    val deviceId: String,
    val displayName: String,
    val targetHostIndex: Int,
    val success: Boolean,
    val ackReceived: Boolean,
    val message: String,
    val elapsedMs: Long
)

/**
 * Aggregated result of switching a group of Logitech devices (e.g., MX Master 4 + MX Keys).
 */
data class GroupSwitchReport(
    val targetHostIndex: Int,
    val results: List<DeviceSwitchResult>
) {
    val targetHostDisplayNumber: Int get() = targetHostIndex + 1
    val successCount: Int get() = results.count { it.success }
    val failureCount: Int get() = results.count { !it.success }
    val allSucceeded: Boolean get() = results.isNotEmpty() && failureCount == 0
}

/**
 * Executes CHANGE_HOST (0x1814) across all registered devices in a group sequentially
 * and collects per-device success/failure reports.
 */
class MultiDeviceGroupSwitcher(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    fun switchGroup(
        targets: List<GroupDeviceTarget>,
        targetHostIndex: Int,
        ackTimeoutMs: Long = 500L
    ): GroupSwitchReport {
        if (targetHostIndex !in 0..2) {
            val invalid = targets.map { target ->
                DeviceSwitchResult(
                    deviceId = target.id,
                    displayName = target.displayName,
                    targetHostIndex = targetHostIndex,
                    success = false,
                    ackReceived = false,
                    message = "유효하지 않은 타깃 채널: $targetHostIndex (0~2만 허용)",
                    elapsedMs = 0L
                )
            }
            return GroupSwitchReport(targetHostIndex, invalid)
        }

        val results = targets.map { target ->
            val started = clockMs()
            val sessionResult = try {
                target.sessionFactory()
            } catch (t: Throwable) {
                Result.failure(t)
            }

            if (sessionResult.isFailure) {
                DeviceSwitchResult(
                    deviceId = target.id,
                    displayName = target.displayName,
                    targetHostIndex = targetHostIndex,
                    success = false,
                    ackReceived = false,
                    message = "세션 연결 실패: ${sessionResult.exceptionOrNull()?.message ?: "알 수 없는 오류"}",
                    elapsedMs = (clockMs() - started).coerceAtLeast(0L)
                )
            } else {
                val session = sessionResult.getOrThrow()
                when (val outcome = session.setCurrentHost(targetHostIndex, ackTimeoutMs)) {
                    is HostSwitchOutcome.Switched -> DeviceSwitchResult(
                        deviceId = target.id,
                        displayName = target.displayName,
                        targetHostIndex = targetHostIndex,
                        success = true,
                        ackReceived = outcome.ackReceived,
                        message = outcome.detail,
                        elapsedMs = (clockMs() - started).coerceAtLeast(0L)
                    )
                    is HostSwitchOutcome.Failed -> DeviceSwitchResult(
                        deviceId = target.id,
                        displayName = target.displayName,
                        targetHostIndex = targetHostIndex,
                        success = false,
                        ackReceived = false,
                        message = outcome.reason,
                        elapsedMs = (clockMs() - started).coerceAtLeast(0L)
                    )
                }
            }
        }

        return GroupSwitchReport(targetHostIndex = targetHostIndex, results = results)
    }
}
