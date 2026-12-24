package com.dawncourse.core.data.local.startup

import com.dawncourse.core.domain.repository.OperationalDataReadiness
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runtime 外层锁、状态和句柄发布的纯 JVM 测试。 */
class DatabaseStartupRuntimeControllerTest {
    @Test
    fun fullInitializationRunsInsideSingleOuterCriticalSection() {
        val events = mutableListOf<String>()
        val database = Any()
        val controller = DatabaseStartupRuntimeController(
            criticalSection = object : DatabaseStartupCriticalSection {
                override fun run(block: () -> Unit) {
                    events += "lock"
                    try {
                        block()
                    } finally {
                        events += "unlock"
                    }
                }
            },
            initializer = DatabaseStartupInitializer {
                events += "recover-journal"
                events += "inspect-files"
                events += "prepare-envelope"
                events += "open-and-verify-room"
                DatabaseStartupInitialization.Ready(database, migratedPlaintextThisRun = false)
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(OperationalDataReadiness.READY, controller.readiness())
        assertSame(database, controller.requireReadyHandle())
        assertEquals(
            listOf(
                "lock",
                "recover-journal",
                "inspect-files",
                "prepare-envelope",
                "open-and-verify-room",
                "unlock"
            ),
            events
        )
    }

    @Test
    fun failurePublishesRecoveryAndNeverExposesHandle() {
        val controller = DatabaseStartupRuntimeController<Any>(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                DatabaseStartupInitialization.RecoveryRequired(
                    DatabaseRecoveryReason.KeyMissingOrInvalid
                )
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(OperationalDataReadiness.RECOVERY_REQUIRED, controller.readiness())
        assertEquals(
            DatabaseRuntimeState.RecoveryRequired(DatabaseRecoveryReason.KeyMissingOrInvalid),
            controller.state.value
        )
        runCatching { controller.requireReadyHandle() }
            .onSuccess { error("恢复状态不得暴露数据库句柄") }
    }

    @Test
    fun repeatedStartDoesNotRunInitializationTwice() {
        var calls = 0
        val controller = DatabaseStartupRuntimeController(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                calls += 1
                DatabaseStartupInitialization.Ready(Any(), migratedPlaintextThisRun = false)
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        controller.start(scope)
        controller.start(scope)

        assertEquals(1, calls)
    }

    @Test
    fun outerLockFailurePublishesBlockedInsteadOfFakeRecovery() {
        val controller = DatabaseStartupRuntimeController<Any>(
            criticalSection = DatabaseStartupCriticalSection { error("模拟锁失败") },
            initializer = DatabaseStartupInitializer { error("不应进入 initializer") },
            ioDispatcher = Dispatchers.Unconfined
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(DatabaseRuntimeState.StartupBlocked, controller.state.value)
        assertEquals(OperationalDataReadiness.RECOVERY_REQUIRED, controller.readiness())
    }

    @Test
    fun readyCanEnterRuntimeRecoveryAndRejectNewHandleAccess() {
        val database = Any()
        val controller = readyController(database)

        controller.enterRuntimeRecovery(
            DatabaseRecoveryReason.RestoreFailed,
            DatabaseRecoveryEntryMode.RESTART_REQUIRED,
        )

        assertEquals(
            DatabaseRuntimeState.RecoveryRequired(
                DatabaseRecoveryReason.RestoreFailed,
                DatabaseRecoveryEntryMode.RESTART_REQUIRED,
            ),
            controller.state.value,
        )
        assertEquals(OperationalDataReadiness.RECOVERY_REQUIRED, controller.readiness())
        assertThrows(IllegalStateException::class.java) { controller.requireReadyHandle() }
    }

    @Test
    fun recoveryBeforeCreationSkipsFactoryWithoutWeakeningHandleGuard() {
        val controller = readyController(Any())
        controller.enterRuntimeRecovery(
            DatabaseRecoveryReason.RestoreFailed,
            DatabaseRecoveryEntryMode.RESTART_REQUIRED,
        )
        var calls = 0

        val created = controller.runWhileReady {
            calls += 1
            Any()
        }

        assertEquals(null, created)
        assertEquals(0, calls)
        assertThrows(IllegalStateException::class.java) { controller.requireReadyHandle() }
    }

    @Test
    fun providerCanResolveThePublishedHandleWhileReadyFactoryWaitsForProvider() {
        val handle = Any()
        val controller = readyController(handle)
        val providerLock = ReentrantLock()
        val providerEntered = CountDownLatch(1)
        val factoryEntered = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val provider = executor.submit<Any> {
                providerLock.withLock {
                    providerEntered.countDown()
                    check(factoryEntered.await(5, TimeUnit.SECONDS))
                    controller.requireReadyHandle()
                }
            }
            assertTrue(providerEntered.await(5, TimeUnit.SECONDS))
            val factory = executor.submit<Any?> {
                controller.runWhileReady {
                    factoryEntered.countDown()
                    // 模拟首次注入等待已有持有者的 scoped provider，超时仅用于让失败可退出。
                    check(providerLock.tryLock(5, TimeUnit.SECONDS)) { "provider 与 Runtime 形成锁环" }
                    try {
                        controller.requireReadyHandle()
                    } finally {
                        providerLock.unlock()
                    }
                }
            }

            assertSame(handle, provider.get(10, TimeUnit.SECONDS))
            assertSame(handle, factory.get(10, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun creationBeforeRecoveryCompletesBeforeRecoveryIsPublished() {
        val controller = readyController(Any())
        val factoryEntered = CountDownLatch(1)
        val finishFactory = CountDownLatch(1)
        val recoveryAttempted = CountDownLatch(1)
        val factoryThread = AtomicReference<Thread>()
        val recoveryThread = AtomicReference<Thread>()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val creation = executor.submit<String?> {
                controller.runWhileReady {
                    factoryThread.set(Thread.currentThread())
                    factoryEntered.countDown()
                    check(finishFactory.await(10, TimeUnit.SECONDS))
                    "created"
                }
            }
            assertTrue(factoryEntered.await(5, TimeUnit.SECONDS))
            val recovery = executor.submit {
                recoveryThread.set(Thread.currentThread())
                recoveryAttempted.countDown()
                controller.enterRuntimeRecovery(
                    DatabaseRecoveryReason.RestoreFailed,
                    DatabaseRecoveryEntryMode.RESTART_REQUIRED,
                )
            }
            assertTrue(recoveryAttempted.await(5, TimeUnit.SECONDS))
            val waitingThread = requireNotNull(recoveryThread.get())
            assertTrue("恢复线程必须已阻塞在同步锁上", awaitBlocked(waitingThread))
            val blockedInfo = requireNotNull(
                ManagementFactory.getThreadMXBean().dumpAllThreads(false, false)
                    .singleOrNull { it.threadName == waitingThread.name },
            )
            assertEquals(
                "恢复线程必须等待工厂线程持有的锁",
                requireNotNull(factoryThread.get()).name,
                blockedInfo.lockOwnerName,
            )
            assertEquals(DatabaseRuntimeState.Ready, controller.state.value)

            finishFactory.countDown()
            assertEquals("created", creation.get(5, TimeUnit.SECONDS))
            recovery.get(5, TimeUnit.SECONDS)
            assertTrue(controller.state.value is DatabaseRuntimeState.RecoveryRequired)
            assertThrows(IllegalStateException::class.java) { controller.requireReadyHandle() }
        } finally {
            finishFactory.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun readyFactoryFailurePropagatesItsOriginalException() {
        val controller = readyController(Any())
        val failure = IllegalArgumentException("真实工厂错误")

        val caught = assertThrows(IllegalArgumentException::class.java) {
            controller.runWhileReady<Any> { throw failure }
        }

        assertSame(failure, caught)
        assertEquals(DatabaseRuntimeState.Ready, controller.state.value)
    }

    @Test
    fun markerRetryCanOnlyAdvanceToRestartRequiredAndNeverBackToReady() {
        val controller = readyController(Any())
        controller.enterRuntimeRecovery(
            DatabaseRecoveryReason.RestoreFailed,
            DatabaseRecoveryEntryMode.MARKER_RETRY_REQUIRED,
        )

        controller.enterRuntimeRecovery(
            DatabaseRecoveryReason.RestoreFailed,
            DatabaseRecoveryEntryMode.RESTART_REQUIRED,
        )
        assertEquals(
            DatabaseRecoveryEntryMode.RESTART_REQUIRED,
            (controller.state.value as DatabaseRuntimeState.RecoveryRequired).entryMode,
        )

        controller.enterRuntimeRecovery(
            DatabaseRecoveryReason.RestoreFailed,
            DatabaseRecoveryEntryMode.ACTIONS_AVAILABLE,
        )
        assertEquals(
            DatabaseRecoveryEntryMode.RESTART_REQUIRED,
            (controller.state.value as DatabaseRuntimeState.RecoveryRequired).entryMode,
        )
    }

    @Test
    fun postReadyActionObservesReadyAndSuccessKeepsReady() {
        val events = mutableListOf<String>()
        lateinit var controller: DatabaseStartupRuntimeController<Any>
        controller = DatabaseStartupRuntimeController(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                DatabaseStartupInitialization.Ready(
                    handle = Any(),
                    migratedPlaintextThisRun = false,
                    postReadyAction = DatabasePostReadyAction(
                        runAction = {
                            assertEquals(DatabaseRuntimeState.Ready, controller.state.value)
                            events += "post-ready"
                            DatabasePostReadyResult.Complete
                        },
                        failClosedAfterUnexpectedException = {
                            error("成功路径不得进入 fail-closed")
                        },
                    ),
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(listOf("post-ready"), events)
        assertEquals(DatabaseRuntimeState.Ready, controller.state.value)
    }

    @Test
    fun postReadyRecoveryIsPublishedOnlyAfterMarkerAndGateActionCompletes() {
        val events = mutableListOf<String>()
        lateinit var controller: DatabaseStartupRuntimeController<Any>
        controller = DatabaseStartupRuntimeController(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                DatabaseStartupInitialization.Ready(
                    handle = Any(),
                    migratedPlaintextThisRun = false,
                    postReadyAction = DatabasePostReadyAction(
                        runAction = {
                            assertEquals(DatabaseRuntimeState.Ready, controller.state.value)
                            events += "marker"
                            events += "gate"
                            DatabasePostReadyResult.RecoveryRequired(
                                DatabaseRecoveryReason.IntegrityVerificationFailed,
                                DatabaseRecoveryEntryMode.RESTART_REQUIRED,
                            )
                        },
                        failClosedAfterUnexpectedException = {
                            error("稳定结果不得再次进入 fail-closed")
                        },
                    ),
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(listOf("marker", "gate"), events)
        assertEquals(
            DatabaseRuntimeState.RecoveryRequired(
                DatabaseRecoveryReason.IntegrityVerificationFailed,
                DatabaseRecoveryEntryMode.RESTART_REQUIRED,
            ),
            controller.state.value,
        )
    }

    @Test
    fun unexpectedPostReadyExceptionMustRunFailClosedProtocolBeforePublishingRecovery() {
        val events = mutableListOf<String>()
        val controller = DatabaseStartupRuntimeController(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                DatabaseStartupInitialization.Ready(
                    handle = Any(),
                    migratedPlaintextThisRun = false,
                    postReadyAction = DatabasePostReadyAction(
                        runAction = { error("模拟 post-ready 未预期异常") },
                        failClosedAfterUnexpectedException = {
                            events += "fail-closed"
                            DatabasePostReadyResult.RecoveryRequired(
                                DatabaseRecoveryReason.IntegrityVerificationFailed,
                                DatabaseRecoveryEntryMode.RESTART_REQUIRED,
                            )
                        },
                    ),
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

        assertEquals(
            DatabaseRuntimeState.RecoveryRequired(
                DatabaseRecoveryReason.IntegrityVerificationFailed,
                DatabaseRecoveryEntryMode.RESTART_REQUIRED,
            ),
            controller.state.value,
        )
        assertEquals(OperationalDataReadiness.RECOVERY_REQUIRED, controller.readiness())
        assertEquals(listOf("fail-closed"), events)
    }

    private fun readyController(database: Any): DatabaseStartupRuntimeController<Any> {
        val controller = DatabaseStartupRuntimeController(
            criticalSection = DatabaseStartupCriticalSection { block -> block() },
            initializer = DatabaseStartupInitializer {
                DatabaseStartupInitialization.Ready(database, migratedPlaintextThisRun = false)
            },
            ioDispatcher = Dispatchers.Unconfined,
        )
        controller.start(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        return controller
    }

    /** 等到线程真正进入 monitor 等待，而非以一次 Future 超时推断竞态顺序。 */
    private fun awaitBlocked(thread: Thread): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (thread.state == Thread.State.BLOCKED) return true
            Thread.sleep(1)
        }
        return thread.state == Thread.State.BLOCKED
    }
}
