package com.audiobookshelf.app.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression cover for the dead mini player after a cold start.
 *
 * Reported twice: close the app, reopen it, and a mini player is sitting there with no episode
 * title whose play button does nothing at all. The webview restores lastPlaybackSession from the
 * database and shows a player for it, while the service is brand new and holds no session - so
 * play() recovered nothing, ran against a player with no media, and playPause() reported success
 * anyway.
 */
class PlaybackResumeRulesTest {

  /** The cold-start case: a fresh player has no media. */
  @Test
  fun `an empty player needs preparing`() {
    assertTrue(playerNeedsPreparing(Player.STATE_IDLE, 0))
  }

  /** Idle counts even if a media item is somehow still attached. */
  @Test
  fun `an idle player needs preparing`() {
    assertTrue(playerNeedsPreparing(Player.STATE_IDLE, 1))
  }

  /** No media counts even when the state looks healthy. */
  @Test
  fun `a ready player with nothing loaded needs preparing`() {
    assertTrue(playerNeedsPreparing(Player.STATE_READY, 0))
  }

  /** An ordinary pause must not be re-prepared: that would restart the episode. */
  @Test
  fun `a paused player does not need preparing`() {
    assertFalse(playerNeedsPreparing(Player.STATE_READY, 1))
    assertFalse(playerNeedsPreparing(Player.STATE_BUFFERING, 1))
  }

  /** The service's own session is the live truth; the stored record can lag behind it. */
  @Test
  fun `prefers the session the service already holds`() {
    assertEquals("live", sessionToResume("live", "stored"))
  }

  /** The bug: on a cold start this was null, and nothing looked any further. */
  @Test
  fun `falls back to the stored session when the service has none`() {
    assertEquals("stored", sessionToResume(null, "stored"))
  }

  /** Nothing to resume is the one case a play button should honestly report doing nothing. */
  @Test
  fun `has nothing to resume when neither exists`() {
    assertNull(sessionToResume<String>(null, null))
  }

  /** A server session on a fresh process: no connection is selected yet. */
  @Test
  fun `restores the server connection for a server session on a new process`() {
    assertTrue(needsServerConnectionRestored("cfg-1", false, null))
  }

  /** Already connected to the right server - reselecting it would be pointless work. */
  @Test
  fun `leaves the connection alone when it already matches`() {
    assertFalse(needsServerConnectionRestored("cfg-1", false, "cfg-1"))
  }

  /** Connected to a different server than the session came from. */
  @Test
  fun `restores the connection when a different server is selected`() {
    assertTrue(needsServerConnectionRestored("cfg-1", false, "cfg-2"))
  }

  /** A downloaded episode plays off disk and needs no server at all. */
  @Test
  fun `needs no server connection for a local session`() {
    assertFalse(needsServerConnectionRestored("cfg-1", true, null))
  }

  /** A session with no server recorded against it cannot name one to restore. */
  @Test
  fun `needs no server connection when the session names none`() {
    assertFalse(needsServerConnectionRestored(null, false, null))
    assertFalse(needsServerConnectionRestored("", false, null))
  }

  /**
   * The second half of the bug. The first fix found the stored session and prepared it, and the
   * app went from doing nothing to *looking* like it was starting and still playing no audio:
   * since Audiobookshelf 2.22 a server track is fetched from /public/session/<id>/track/<n>, an
   * address scoped to a session the server closed when the app did. Every URL 404s.
   */
  @Test
  fun `asks the server for a new session rather than replaying a closed one`() {
    assertEquals(ResumeStrategy.REQUEST_NEW_SESSION, resumeStrategy(true, false))
  }

  /** A download's tracks are files on disk; their URLs outlive any server session. */
  @Test
  fun `prepares a stored local session directly`() {
    assertEquals(ResumeStrategy.PREPARE_STORED, resumeStrategy(true, true))
  }

  /** Nothing stored: the one case a play button should report doing nothing. */
  @Test
  fun `has no strategy when there is no session`() {
    assertEquals(ResumeStrategy.NOTHING, resumeStrategy(false, false))
    assertEquals(ResumeStrategy.NOTHING, resumeStrategy(false, true))
  }

  // The car-resume regression, with the numbers from the reporting device's log: the episode
  // started at 0 at 17:26, was paused - and saved - at 1567.8s at 17:40, and the next morning the
  // car's play button resumed it from 0.

  @Test
  fun `a later progress record wins over the position the session started at`() {
    val startedAt = 1_797_722_787_000L
    val pausedAt = 1_797_723_640_614L
    assertEquals(1567.813, resumePositionSeconds(0.0, startedAt, 1567.813, pausedAt), 0.0)
  }

  @Test
  fun `a stored session newer than the progress record keeps its own position`() {
    assertEquals(300.0, resumePositionSeconds(300.0, 2_000L, 120.0, 1_000L), 0.0)
  }

  @Test
  fun `no progress record falls back to the stored session`() {
    assertEquals(42.0, resumePositionSeconds(42.0, 1_000L, null, null), 0.0)
  }

  @Test
  fun `an unusable progress position falls back to the stored session`() {
    assertEquals(42.0, resumePositionSeconds(42.0, 1_000L, Double.NaN, 2_000L), 0.0)
  }

  @Test
  fun `a tie goes to the progress record`() {
    assertEquals(90.0, resumePositionSeconds(60.0, 1_000L, 90.0, 1_000L), 0.0)
  }
}
