// SPDX-License-Identifier: GPL-2.0-or-later
package com.github.damontecres.wholphin.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class PageJobTest {
    private val first = UUID(0, 1)
    private val second = UUID(0, 2)
    private val events = mutableListOf<String>()

    private fun TestScope.start(
        job: PageJob,
        id: UUID,
        name: String,
    ) {
        job.start(id) {
            events += "$name starts"
            try {
                awaitCancellation()
            } finally {
                events += "$name ends"
            }
        }
        runCurrent()
    }

    @Test
    fun aLateRequestOfThePageBeforeChangesNothing() =
        runTest {
            val job = PageJob(backgroundScope)
            job.open(first)
            job.open(second)
            start(job, second, "second")
            start(job, first, "first")
            job.close(first)
            runCurrent()
            assertEquals(listOf("second starts"), events)
        }

    @Test
    fun theNextPageAndClosingEndTheWork() =
        runTest {
            val job = PageJob(backgroundScope)
            job.open(first)
            start(job, first, "first")
            job.open(second)
            runCurrent()
            assertEquals(listOf("first starts", "first ends"), events)
            start(job, second, "second")
            job.close(second)
            runCurrent()
            start(job, second, "late")
            assertEquals(listOf("first starts", "first ends", "second starts", "second ends"), events)
        }

    @Test
    fun theSamePageGoesOnOneAtATime() =
        runTest {
            val job = PageJob(backgroundScope)
            var running = 0
            job.open(first)
            repeat(3) {
                job.start(first) {
                    running++
                    assertEquals(1, running)
                    try {
                        delay(10)
                        events += "done"
                    } finally {
                        running--
                    }
                }
                runCurrent()
                job.open(first)
            }
            delay(100)
            assertEquals(listOf("done"), events)
        }

    /** Decoding a picture can't be interrupted, so cancelled work goes on for a while. The third request cancels the one that waits for it. */
    @Test
    fun workThatEndsSlowlyIsWaitedForByEveryNextOne() =
        runTest {
            val job = PageJob(backgroundScope)
            var running = 0
            val pages = List(4) { UUID(0, it.toLong()) }
            for ((n, page) in pages.withIndex()) {
                job.open(page)
                job.start(page) {
                    running++
                    assertEquals("work at the same time", 1, running)
                    events += "$n starts"
                    try {
                        if (n < pages.lastIndex) awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { delay(1000) }
                        running--
                        events += "$n ends"
                    }
                }
                runCurrent()
            }
            delay(5000)
            assertEquals(listOf("0 starts", "0 ends", "3 starts", "3 ends"), events)
        }
}
