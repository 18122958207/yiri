package com.yiri.days

import android.app.usage.UsageEvents
import com.yiri.days.control.Engine
import com.yiri.days.control.ScGuard
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenRecoveryTest {
    @Test fun foregroundEventsTrackBackground() {
        var fg = ScGuard.nextForeground("", UsageEvents.Event.ACTIVITY_RESUMED, "com.a")
        assertEquals("com.a", fg)
        // 同包内切活动：先暂停旧活动再恢复新活动，最终仍是同一应用
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.ACTIVITY_PAUSED, "com.a")
        assertEquals("", fg)
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.ACTIVITY_RESUMED, "com.a")
        assertEquals("com.a", fg)
        // 切到别的应用：旧应用退后台不清掉新前台
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.ACTIVITY_RESUMED, "com.b")
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.MOVE_TO_BACKGROUND, "com.a")
        assertEquals("com.b", fg)
        // 退回桌面/应用退后台：清空，不再按旧应用扣时间
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.MOVE_TO_BACKGROUND, "com.b")
        assertEquals("", fg)
        fg = ScGuard.nextForeground("com.a", UsageEvents.Event.ACTIVITY_STOPPED, "com.a")
        assertEquals("", fg)
        // 回到原应用重新计入
        fg = ScGuard.nextForeground(fg, UsageEvents.Event.ACTIVITY_RESUMED, "com.a")
        assertEquals("com.a", fg)
    }

    @Test fun refillRateMatchesSetting() {
        // 离开 60 秒、回充 50% → 恢复 30 秒
        assertEquals(30L, Engine.refill(0, 1200, 60_000, 50, false))
        // 回充 100%：离开 60 秒恢复 60 秒
        assertEquals(60L, Engine.refill(0, 1200, 60_000, 100, false))
        // 不能超过本次额度
        assertEquals(1200L, Engine.refill(1190, 1200, 60_000, 100, false))
        // 正在使用不回充
        assertEquals(100L, Engine.refill(100, 1200, 60_000, 100, true))
    }
}
