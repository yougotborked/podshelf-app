package com.audiobookshelf.app.media

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.audiobookshelf.app.data.LocalMediaProgress
import com.audiobookshelf.app.data.MediaProgress
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.player.PlayerNotificationService
import com.audiobookshelf.app.plugins.AbsLogger
import com.audiobookshelf.app.server.ApiHandler
import java.util.*
import kotlin.concurrent.schedule

data class MediaProgressSyncData(
        var timeListened: Long, // seconds
        var duration: Double, // seconds
        var currentTime: Double // seconds
)

data class SyncResult(
        var serverSyncAttempted: Boolean,
        var serverSyncSuccess: Boolean?,
        var serverSyncMessage: String?
)

class MediaProgressSyncer(
        val playerNotificationService: PlayerNotificationService,
        private val apiHandler: ApiHandler
) {
  private val tag = "MediaProgressSync"
  // Default sync interval when on a metered network. Reduced from 60s so
  // progress updates happen sooner when auto continuing playback.
  private val METERED_CONNECTION_SYNC_INTERVAL = 30000

  private var listeningTimerTask: TimerTask? = null
  var listeningTimerRunning: Boolean = false

  private var lastSyncTime: Long = 0
  // When the server was last sent progress. Separate from lastSyncTime, which a local item's sync
  // resets on every tick - see shouldSendServerSync.
  private var lastServerSyncTime: Long = 0
  private var failedSyncs: Int = 0

  var currentPlaybackSession: PlaybackSession? = null // copy of pb session currently syncing
  var currentLocalMediaProgress: LocalMediaProgress? = null

  // The download's progress row for a session that is streaming from the server, so a streamed
  // play keeps the downloaded copy current. Resolved once per session: the lookup reads every
  // local progress row, and sync runs on a timer. linkedLocalLookupDone separates "no row for
  // this item" from "not looked yet", so a miss is not retried on every tick.
  private var linkedLocalMediaProgress: LocalMediaProgress? = null
  private var linkedLocalLookupDone: Boolean = false

  private val currentDisplayTitle
    get() = currentPlaybackSession?.displayTitle ?: "Unset"
  val currentIsLocal
    get() = currentPlaybackSession?.isLocal == true
  val currentSessionId
    get() = currentPlaybackSession?.id ?: ""
  private val currentPlaybackDuration
    get() = currentPlaybackSession?.duration ?: 0.0

  fun start(playbackSession: PlaybackSession) {
    if (listeningTimerRunning) {
      Log.d(tag, "start: Timer already running for $currentDisplayTitle")
      if (playbackSession.id != currentSessionId) {
        Log.d(tag, "Playback session changed, reset timer")
        currentLocalMediaProgress = null
        resetLinkedLocalProgress()
        listeningTimerTask?.cancel()
        lastSyncTime = 0L
        Log.d(tag, "start: Set last sync time 0 $lastSyncTime")
        failedSyncs = 0
      } else {
        return
      }
    } else if (playbackSession.id != currentSessionId) {
      currentLocalMediaProgress = null
      resetLinkedLocalProgress()
    }

    listeningTimerRunning = true
    lastSyncTime = System.currentTimeMillis()
    lastServerSyncTime = lastSyncTime
    currentPlaybackSession = playbackSession.clone()
    Log.d(
            tag,
            "start: init last sync time $lastSyncTime with playback session id=${currentPlaybackSession?.id}"
    )

    listeningTimerTask =
            Timer("ListeningTimer", false).schedule(15000L, 15000L) {
              Handler(Looper.getMainLooper()).post() {
                if (playerNotificationService.currentPlayer.isPlaying) {
                  // Never sync a session the player has already moved off. The server closes the
                  // old session, so every attempt fails, and the position being reported belongs
                  // to the item now playing - which lands on the wrong item's progress.
                  val playingSessionId = playerNotificationService.currentPlaybackSession?.id
                  if (playingSessionId != null && playingSessionId != currentSessionId) {
                    AbsLogger.info(
                            "MediaProgressSyncer",
                            "Playback moved to session $playingSessionId while syncing $currentSessionId (title: \"$currentDisplayTitle\"), stopping this timer"
                    )
                    listeningTimerTask?.cancel()
                    listeningTimerTask = null
                    listeningTimerRunning = false
                    return@post
                  }

                  // Set auto sleep timer if enabled and within start/end time
                  playerNotificationService.sleepTimerManager.checkAutoSleepTimer()

                  // Every tick on an unmetered network, else at most every metered interval
                  val shouldSyncServer =
                          shouldSendServerSync(
                                  PlayerNotificationService.isUnmeteredNetwork,
                                  System.currentTimeMillis(),
                                  lastServerSyncTime,
                                  METERED_CONNECTION_SYNC_INTERVAL.toLong()
                          )

                  val currentTime = playerNotificationService.getCurrentTimeSeconds()
                  if (currentTime > 0) {
                    sync(shouldSyncServer, currentTime) { syncResult ->
                      Log.d(tag, "Sync complete")

                      currentPlaybackSession?.let { playbackSession ->
                        MediaEventManager.saveEvent(playbackSession, syncResult)
                      }
                    }
                  }
                }
              }
            }
  }

  fun play(playbackSession: PlaybackSession) {
    Log.d(tag, "play ${playbackSession.displayTitle}")
    MediaEventManager.playEvent(playbackSession)

    start(playbackSession)
  }

  fun stop(shouldSync: Boolean? = true, cb: () -> Unit) {
    if (!listeningTimerRunning) {
      reset()
      return cb()
    }

    listeningTimerTask?.cancel()
    listeningTimerTask = null
    listeningTimerRunning = false
    Log.d(tag, "stop: Stopping listening for $currentDisplayTitle")

    val currentTime =
            if (shouldSync == true) playerNotificationService.getCurrentTimeSeconds() else 0.0
    if (currentTime > 0) { // Current time should always be > 0 on stop
      sync(true, currentTime) { syncResult ->
        currentPlaybackSession?.let { playbackSession ->
          MediaEventManager.stopEvent(playbackSession, syncResult)
        }

        reset()
        cb()
      }
    } else {
      currentPlaybackSession?.let { playbackSession ->
        MediaEventManager.stopEvent(playbackSession, null)
      }

      reset()
      cb()
    }
  }

  fun pause(cb: () -> Unit) {
    if (!listeningTimerRunning) return

    listeningTimerTask?.cancel()
    listeningTimerTask = null
    listeningTimerRunning = false
    Log.d(tag, "pause: Pausing progress syncer for $currentDisplayTitle")
    Log.d(tag, "pause: Last sync time $lastSyncTime")

    val currentTime = playerNotificationService.getCurrentTimeSeconds()
    if (currentTime > 0) { // Current time should always be > 0 on pause
      sync(true, currentTime) { syncResult ->
        lastSyncTime = 0L
        Log.d(tag, "pause: Set last sync time 0 $lastSyncTime")
        failedSyncs = 0

        currentPlaybackSession?.let { playbackSession ->
          MediaEventManager.pauseEvent(playbackSession, syncResult)
        }

        cb()
      }
    } else {
      lastSyncTime = 0L
      Log.d(tag, "pause: Set last sync time 0 $lastSyncTime (current time < 0)")
      failedSyncs = 0

      currentPlaybackSession?.let { playbackSession ->
        MediaEventManager.pauseEvent(playbackSession, null)
      }

      cb()
    }
  }

  fun finished(cb: () -> Unit) {
    if (!listeningTimerRunning) {
      Log.d(tag, "finished: Timer not running for $currentDisplayTitle")

      currentPlaybackSession?.let { playbackSession ->
        MediaEventManager.finishedEvent(playbackSession, null)
      }

      reset()
      cb()
      return
    }

    listeningTimerTask?.cancel()
    listeningTimerTask = null
    listeningTimerRunning = false
    Log.d(tag, "finished: Stopping listening for $currentDisplayTitle")

    sync(true, currentPlaybackSession?.duration ?: 0.0) { syncResult ->
      val completedSession = currentPlaybackSession
      reset()

      completedSession?.let { playbackSession ->
        MediaEventManager.finishedEvent(playbackSession, syncResult)
      }

      cb()
    }
  }

  fun seek() {
    currentPlaybackSession?.currentTime = playerNotificationService.getCurrentTimeSeconds()
    Log.d(tag, "seek: $currentDisplayTitle, currentTime=${currentPlaybackSession?.currentTime}")

    if (currentPlaybackSession == null) {
      Log.e(tag, "seek: Playback session not set")
      return
    }

    MediaEventManager.seekEvent(currentPlaybackSession!!, null)
  }

  // Currently unused
  fun syncFromServerProgress(mediaProgress: MediaProgress) {
    currentPlaybackSession?.let {
      it.updatedAt = mediaProgress.lastUpdate
      it.currentTime = mediaProgress.currentTime

      MediaEventManager.syncEvent(
              mediaProgress,
              "Received from server get media progress request while playback session open"
      )
      saveLocalProgress(it)
    }
  }

  fun sync(shouldSyncServer: Boolean, currentTime: Double, cb: (SyncResult?) -> Unit) {
    if (lastSyncTime <= 0) {
      Log.e(tag, "Last sync time is not set $lastSyncTime")
      return cb(null)
    }

    val diffSinceLastSync = System.currentTimeMillis() - lastSyncTime
    if (diffSinceLastSync < 1000L) {
      return cb(null)
    }
    val listeningTimeToAdd = diffSinceLastSync / 1000L

    val syncData = MediaProgressSyncData(listeningTimeToAdd, currentPlaybackDuration, currentTime)
    currentPlaybackSession?.syncData(syncData)

    if (currentPlaybackSession?.progress?.isNaN() == true) {
      Log.e(
              tag,
              "Current Playback Session invalid progress ${currentPlaybackSession?.progress} | Current Time: ${currentPlaybackSession?.currentTime} | Duration: ${currentPlaybackSession?.getTotalDuration()}"
      )
      return cb(null)
    }

    val hasNetworkConnection = DeviceManager.checkConnectivity(playerNotificationService)

    // Save playback session to db (server linked sessions only)
    //   Sessions are removed once successfully synced with the server
    currentPlaybackSession?.let { DeviceManager.dbManager.savePlaybackSession(it) }

    // Keep a downloaded copy of this item in step with what is being streamed. Deliberately
    // before the network branches below: the point is that the device's own record is right even
    // when the server sync does not happen or fails.
    if (!currentIsLocal) {
      currentPlaybackSession?.let { saveLinkedLocalProgress(it) }
    }

    // Bind this sync to the session it was started for. The callbacks below run after the HTTP
    // round trip, and by then the queue may have advanced: an episode that reaches its end syncs
    // its final position while handlePlaybackEnded is already preparing the next item, so
    // currentPlaybackSession is the next item or null. Re-reading it in the callback logged the
    // wrong title ("Unset") and an empty session id, and removed the wrong row from the session
    // db - which left the finished episode's session queued to be replayed later.
    val syncingSessionId = currentSessionId
    val syncingTitle = currentDisplayTitle

    if (currentIsLocal) {
      val localSession = currentPlaybackSession
      if (localSession == null) {
        // Callers chain off this callback (handlePlaybackEnded advances the play queue from it),
        // so it has to fire even when there is nothing to save
        Log.e(tag, "sync: No current playback session to save local progress for")
        return cb(null)
      }
      // Save local progress sync
      localSession.let {
        saveLocalProgress(it)
        lastSyncTime = System.currentTimeMillis()

        Log.d(
                tag,
                "Sync local device current serverConnectionConfigId=${DeviceManager.serverConnectionConfig?.id}"
        )
        AbsLogger.info("MediaProgressSyncer", "sync: Saved local progress (title: \"$currentDisplayTitle\") (currentTime: $currentTime) (session id: ${it.id})")

        // Local library item is linked to a server library item
        // Send sync to server also if connected to this server and local item belongs to this
        // server
        val isConnectedToSameServer = it.serverConnectionConfigId != null && DeviceManager.serverConnectionConfig?.id == it.serverConnectionConfigId
        if (hasNetworkConnection &&
                        shouldSyncServer &&
                        !it.libraryItemId.isNullOrEmpty() &&
                        isConnectedToSameServer
        ) {
          lastServerSyncTime = System.currentTimeMillis()
          apiHandler.sendLocalProgressSync(it) { syncSuccess, errorMsg ->
            val stillCurrent = currentSessionId == it.id

            if (syncSuccess) {
              if (stillCurrent) {
                failedSyncs = 0
                playerNotificationService.alertSyncSuccess()
              }
              DeviceManager.dbManager.removePlaybackSession(it.id) // Remove session from db
              AbsLogger.info("MediaProgressSyncer", "sync: Successfully synced local progress (title: \"$syncingTitle\") (currentTime: $currentTime) (session id: ${it.id})")
            } else {
              if (stillCurrent) {
                failedSyncs++
                if (failedSyncs == 2) {
                  playerNotificationService.alertSyncFailing() // Show alert in client
                  failedSyncs = 0
                }
              }
              AbsLogger.error("MediaProgressSyncer", "sync: Local progress sync failed (count: $failedSyncs) (title: \"$syncingTitle\") (currentTime: $currentTime) (session id: ${it.id}) (${DeviceManager.serverConnectionConfigName})")
            }

            cb(SyncResult(true, syncSuccess, errorMsg))
          }
        } else {
          AbsLogger.info("MediaProgressSyncer", "sync: Not sending local progress to server (title: \"$currentDisplayTitle\") (currentTime: $currentTime) (session id: ${it.id}) (hasNetworkConnection: $hasNetworkConnection) (isConnectedToSameServer: $isConnectedToSameServer)")
          cb(SyncResult(false, null, null))
        }
      }
    } else if (hasNetworkConnection && shouldSyncServer) {
      AbsLogger.info("MediaProgressSyncer", "sync: Sending progress sync to server (title: \"$currentDisplayTitle\") (currentTime: $currentTime) (session id: ${currentSessionId}) (${DeviceManager.serverConnectionConfigName})")

      apiHandler.sendProgressSync(syncingSessionId, syncData) { syncSuccess, errorMsg ->
        // Whether the syncer is still on this session. The counters, the sync alerts and
        // lastSyncTime describe what is playing now, so they must not be rewritten on behalf of a
        // session the player has already left.
        val stillCurrent = currentSessionId == syncingSessionId

        if (syncSuccess) {
          AbsLogger.info("MediaProgressSyncer", "sync: Successfully synced progress (title: \"$syncingTitle\") (currentTime: $currentTime) (session id: $syncingSessionId) (${DeviceManager.serverConnectionConfigName})")

          if (stillCurrent) {
            failedSyncs = 0
            playerNotificationService.alertSyncSuccess()
            lastSyncTime = System.currentTimeMillis()
            lastServerSyncTime = lastSyncTime
          }
          // Always the session that was just synced, never whatever is current now
          DeviceManager.dbManager.removePlaybackSession(syncingSessionId)
        } else {
          if (stillCurrent) {
            failedSyncs++
            if (failedSyncs == 2) {
              playerNotificationService.alertSyncFailing() // Show alert in client
              failedSyncs = 0
            }
          }
          AbsLogger.error("MediaProgressSyncer", "sync: Progress sync failed (count: $failedSyncs) (title: \"$syncingTitle\") (currentTime: $currentTime) (session id: $syncingSessionId) (${DeviceManager.serverConnectionConfigName})")
        }
        cb(SyncResult(true, syncSuccess, errorMsg))
      }
    } else {
      AbsLogger.info("MediaProgressSyncer", "sync: Not sending progress to server (title: \"$currentDisplayTitle\") (currentTime: $currentTime) (session id: $currentSessionId) (${DeviceManager.serverConnectionConfigName}) (hasNetworkConnection: $hasNetworkConnection)")
      cb(SyncResult(false, null, null))
    }
  }

  private fun saveLocalProgress(playbackSession: PlaybackSession) {
    if (currentLocalMediaProgress == null) {
      val mediaProgress =
              DeviceManager.dbManager.getLocalMediaProgress(playbackSession.localMediaProgressId)
      if (mediaProgress == null) {
        currentLocalMediaProgress = playbackSession.getNewLocalMediaProgress()
      } else {
        currentLocalMediaProgress = mediaProgress
        currentLocalMediaProgress?.updateFromPlaybackSession(playbackSession)
      }
    } else {
      currentLocalMediaProgress?.updateFromPlaybackSession(playbackSession)
    }

    currentLocalMediaProgress?.let {
      if (it.progress.isNaN()) {
        Log.e(tag, "Invalid progress on local media progress")
      } else {
        DeviceManager.dbManager.saveLocalMediaProgress(it)
        playerNotificationService.clientEventEmitter?.onLocalMediaProgressUpdate(it)
        Log.d(
                tag,
                "Saved Local Progress Current Time: ID ${it.id} | ${it.currentTime} | Duration ${it.duration} | Progress ${it.progressPercent}%"
        )
      }
    }
  }

  private fun resetLinkedLocalProgress() {
    linkedLocalMediaProgress = null
    linkedLocalLookupDone = false
  }

  /**
   * Writes a streamed session's position onto the downloaded copy's progress row, when there is
   * one. Does nothing for an item that was never downloaded - see
   * ProgressSyncRules.findLocalProgressForServerPlay.
   */
  private fun saveLinkedLocalProgress(playbackSession: PlaybackSession) {
    if (!linkedLocalLookupDone) {
      linkedLocalLookupDone = true
      linkedLocalMediaProgress =
              ProgressSyncRules.findLocalProgressForServerPlay(
                      DeviceManager.dbManager.getAllLocalMediaProgress(),
                      playbackSession.serverConnectionConfigId,
                      playbackSession.libraryItemId,
                      playbackSession.episodeId
              )
      if (linkedLocalMediaProgress != null) {
        AbsLogger.info(
                "MediaProgressSyncer",
                "saveLinkedLocalProgress: Streaming an item that is also downloaded, will keep its local progress in step (title: \"$currentDisplayTitle\") (local progress id: ${linkedLocalMediaProgress?.id})"
        )
      }
    }

    val linked = linkedLocalMediaProgress ?: return
    linked.updateFromPlaybackSession(playbackSession)
    if (linked.progress.isNaN()) {
      Log.e(tag, "saveLinkedLocalProgress: Invalid progress on linked local media progress")
      return
    }
    DeviceManager.dbManager.saveLocalMediaProgress(linked)
    playerNotificationService.clientEventEmitter?.onLocalMediaProgressUpdate(linked)
  }

  fun reset() {
    currentPlaybackSession = null
    currentLocalMediaProgress = null
    resetLinkedLocalProgress()
    lastSyncTime = 0L
    Log.d(tag, "reset: Set last sync time 0 $lastSyncTime")
    failedSyncs = 0
  }
}
