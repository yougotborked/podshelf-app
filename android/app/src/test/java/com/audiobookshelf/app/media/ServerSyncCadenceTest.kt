package com.audiobookshelf.app.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A downloaded episode played on cellular sent the server nothing until it was paused: the
 * metered interval was measured from a timestamp that every 15 second local save reset.
 */
class ServerSyncCadenceTest {

  private val interval = 30_000L

  @Test
  fun `an unmetered network syncs every tick`() {
    assertTrue(shouldSendServerSync(true, 15_000L, 0L, interval))
  }

  @Test
  fun `a metered network waits for the interval`() {
    assertFalse(shouldSendServerSync(false, 15_000L, 0L, interval))
    assertTrue(shouldSendServerSync(false, 30_000L, 0L, interval))
  }

  /**
   * The regression: local saves on every tick must not hold the server back. Measured from the
   * last *server* sync, the second 15 second tick after it is due.
   */
  @Test
  fun `metered ticks reach the server although every tick saved locally`() {
    val lastServerSync = 0L
    var lastLocalSave = 0L
    var sentAt: Long? = null
    for (tick in 1..4) {
      val now = tick * 15_000L
      if (shouldSendServerSync(false, now, lastServerSync, interval)) {
        sentAt = now
        break
      }
      lastLocalSave = now
    }
    assertTrue("server sync never became due (last local save $lastLocalSave)", sentAt == 30_000L)
  }
}
