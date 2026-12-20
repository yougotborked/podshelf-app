package com.audiobookshelf.app.media

/**
 * Whether a periodic sync tick should also send progress to the server.
 *
 * On an unmetered network every tick does. On a metered one the server is told at most every
 * [meteredIntervalMs], measured from the last time it was actually sent progress.
 *
 * That last clause is the whole point. The interval used to be measured from `lastSyncTime`, which
 * a downloaded episode's sync resets on every 15 second tick because it always saves locally - so
 * on cellular the gap never reached 30 seconds and the server heard nothing until playback paused.
 * Anything that kept the pause sync from happening (the car disconnecting, the process dying) left
 * the server, the watch and every other device on the position the episode started from.
 */
fun shouldSendServerSync(
  isUnmetered: Boolean,
  nowMs: Long,
  lastServerSyncMs: Long,
  meteredIntervalMs: Long
): Boolean {
  return isUnmetered || nowMs - lastServerSyncMs >= meteredIntervalMs
}
