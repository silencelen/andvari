package io.silencelen.andvari.server

import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/**
 * The time limit for each test of a class in this module that starts a child process, itself or through a helper, or
 * reads a child's pipe. Each such class carries it as its first member, in one line:
 * `@get:org.junit.Rule val timeLimit = childProcessTimeLimit()`. A later change to the limit is made here only.
 *
 * Each test, with its set-up and tidy-up, then runs in a thread of its own and fails once it runs longer than 8 minutes,
 * with that thread's stack. The failure is kept and the later tests still run, even when that thread ignores interrupts,
 * as a blocked read of a child's pipe does. The rule does not bound the class's constructor or its property initialisers:
 * JUnit makes the test's instance before it applies rules, so a child started there has no limit.
 *
 * The rule does not look for other stuck threads: that search would give each test's thread a new thread group, which a
 * thread pool first made inside that test (Netty, Ktor, coroutine dispatchers) keeps, and a later test can then fail once
 * that emptied group is destroyed.
 *
 * Why 8 minutes: it lies above the tests' own waits (3 minutes for a command of the server fixture, 5 minutes for a
 * command that HostCli's process runner starts), so a test's own, clearer failure comes first; and three times the
 * slowest recorded test plus the longest chain of those waits stays under it (about 7 minutes), so a slow hosted runner
 * stays green.
 */
fun childProcessTimeLimit(): Timeout =
    Timeout.builder().withTimeout(8, TimeUnit.MINUTES).build()
