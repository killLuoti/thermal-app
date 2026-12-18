package com.thermal.analysis

enum class AlarmLevel { NONE, WARNING, ALARM, SUSTAINED }

/**
 * 三级温度报警状态机（带迟滞与持续超限计时）：
 *  - WARNING:  maxT >= warningC（黄色提示）
 *  - ALARM:    maxT >= alarmC（红色提示）
 *  - SUSTAINED: maxT 持续 >= alarmC 超过 sustainedMs（声音+震动+记录）
 * 迟滞：回落时需低于 (阈值 - hysteresisC) 才降级，避免临界抖动。
 */
class AlarmStateMachine(
    var warningC: Double = 37.3,
    var alarmC: Double = 40.0,
    var hysteresisC: Double = 1.0,
    var sustainedMs: Long = 3000
) {
    var level: AlarmLevel = AlarmLevel.NONE
        private set
    private var overSinceMs: Long = -1

    fun update(maxT: Double, nowMs: Long): AlarmLevel {
        if (maxT >= alarmC) {
            if (overSinceMs < 0) overSinceMs = nowMs
            level = if (nowMs - overSinceMs >= sustainedMs) AlarmLevel.SUSTAINED else AlarmLevel.ALARM
        } else if (level == AlarmLevel.ALARM || level == AlarmLevel.SUSTAINED) {
            if (maxT >= alarmC - hysteresisC) {
                // 迟滞保持：仍视为 ALARM（或已触发过 SUSTAINED 时保持 SUSTAINED）
                if (level != AlarmLevel.SUSTAINED) level = AlarmLevel.ALARM
            } else if (maxT >= warningC) {
                overSinceMs = -1
                level = AlarmLevel.WARNING
            } else if (maxT >= warningC - hysteresisC) {
                level = AlarmLevel.WARNING
                overSinceMs = -1
            } else {
                overSinceMs = -1
                level = AlarmLevel.NONE
            }
        } else if (maxT >= warningC) {
            overSinceMs = -1
            level = AlarmLevel.WARNING
        } else if (level == AlarmLevel.WARNING && maxT >= warningC - hysteresisC) {
            // 迟滞保持 WARNING
        } else {
            overSinceMs = -1
            level = AlarmLevel.NONE
        }
        return level
    }

    fun reset() {
        level = AlarmLevel.NONE
        overSinceMs = -1
    }
}
