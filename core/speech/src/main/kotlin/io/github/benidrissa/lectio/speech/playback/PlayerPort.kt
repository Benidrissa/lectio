package io.github.benidrissa.lectio.speech.playback

import java.io.File

/** One sentence in the player's queue. [index] is its place in the request's list of items. */
internal data class QueuedClip(val index: Int, val file: File, val title: String)

/**
 * What the playback engine needs from a player. Items are queued in order, each named by its index in the request.
 * All calls and all events are on the main thread. [Media3Port] is the real one, a fake one drives the tests.
 */
internal interface PlayerPort {
    interface Listener {
        /** The item with this index began to play. */
        fun onItemStarted(index: Int)

        /** The player started or stopped producing sound. */
        fun onPlayingChanged()

        /**
         * Somebody (the notification, the lock screen, a headset, the loss of audio focus, the sleep timer) changed whether
         * playback is wanted. [atEndOfItem] is true when the player paused by itself at the end of an item.
         */
        fun onPlayWhenReadyChanged(playWhenReady: Boolean, atEndOfItem: Boolean)

        /** The last queued item finished. */
        fun onEnded()

        /** The item with this index could not be played (its file is unreadable). */
        fun onItemError(index: Int?)
    }

    var listener: Listener?

    /** True when playback is wanted (even if nothing is queued yet). */
    var playWhenReady: Boolean

    val isPlaying: Boolean

    /** The index of the item at the head of the player, or null when nothing is queued. */
    val currentIndex: Int?

    /** Position in the current item, in milliseconds. */
    val positionMs: Long

    /** Playback speed, pitch kept. */
    fun setSpeed(speed: Float)

    /** Stops what is queued and queues [first] alone. */
    fun replaceQueue(first: QueuedClip)

    /** Adds an item at the end of the queue. If the player had run out of items, it carries on with this one. */
    fun append(item: QueuedClip)

    /** Goes to an item that is in the queue, at [positionMs] in it. */
    fun seekToItem(index: Int, positionMs: Long = 0L)

    /** Takes out of the queue what comes after the item with this index. That item, and what it is doing, is not touched. */
    fun truncateAfter(index: Int)

    /** Empties the queue and stops. */
    fun clear()

    /** Pauses at the end of the sentence being spoken (sleep timer), instead of going on to the next. */
    fun setPauseAtEndOfItem(enabled: Boolean)
}

/** What the notification and the lock screen ask for. They go through the engine, which knows about sentences. */
internal interface Transport {
    fun play()

    fun pause()

    fun stop()

    fun rewind(seconds: Int)

    fun forward(seconds: Int)
}

/** Keeps the playback service bound while a request is active, so that the notification and the lock screen controls exist. */
internal interface ServiceLink {
    fun connect()

    fun disconnect()
}
