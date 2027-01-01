// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Work that belongs to the page on screen, one at a time. A page can still ask for its work while the next one is
 * already open, because it loads its film first: that request is left out, so it doesn't end the work of the new page.
 */
internal class PageJob(
    private val scope: CoroutineScope,
) {
    private var page: UUID? = null
    private var job: Job? = null

    /** Held until the work has really ended. Cancelled work can still take a while, and who waits for it can be cancelled too. */
    private val working = Mutex()

    @Synchronized
    fun open(id: UUID) {
        if (page != id) job?.cancel()
        page = id
    }

    @Synchronized
    fun close(id: UUID) {
        if (page != id) return
        page = null
        job?.cancel()
    }

    @Synchronized
    fun start(
        id: UUID,
        block: suspend () -> Unit,
    ) {
        if (page != id) return
        job?.cancel()
        job = scope.launch { working.withLock { block() } }
    }
}
