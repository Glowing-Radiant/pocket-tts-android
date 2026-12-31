package dev.pockettts.core

import java.util.concurrent.CancellationException

/**
 * Lets work that nobody is listening to yet share an engine with speech. Speech interrupts the pass
 * that is running, and the pass starts again once nothing speaks any more.
 */
class BackgroundPasses {
    private val lock = Any()
    private var speaking = 0
    private var pass: PocketTtsEngine.CancelToken? = null

    /** Interrupts the running pass, if any; it will start again. */
    fun interrupt() = synchronized(lock) { pass?.cancel(); Unit }

    /** Runs [action], which speaks, while no pass runs. */
    fun <T> whileSpeaking(action: () -> T): T {
        synchronized(lock) { speaking++; pass?.cancel() }
        try {
            return action()
        } finally {
            synchronized(lock) { speaking-- }
        }
    }

    /**
     * Runs [action] until it gets through without an interruption, and returns its result. It is given a
     * new token each time. Throws [CancellationException] once [owner] is cancelled.
     */
    fun <T> run(owner: PocketTtsEngine.CancelToken, action: (PocketTtsEngine.CancelToken) -> T): T {
        while (true) {
            if (owner.isCancelled) throw CancellationException("Cancelled")
            val mine = PocketTtsEngine.CancelToken(owner)
            val started = synchronized(lock) { (speaking == 0).also { if (it) pass = mine } }
            if (!started) { Thread.sleep(WAIT_MS); continue }
            val result = try {
                action(mine)
            } finally {
                synchronized(lock) { if (pass === mine) pass = null }
            }
            if (!mine.isCancelled) return result
        }
    }

    private companion object {
        const val WAIT_MS = 20L
    }
}
