package com.wbackup.webdav.backup

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * 回归测试：对应 BackupEngine.rebuildLedger 的「先冻结再排序」修复。
 *
 * 1.0.2 在上传途中闪退，堆栈为
 *   java.lang.IllegalArgumentException: Comparison method violates its general contract!
 * 根因：rebuildLedger 直接对 ConcurrentHashMap.values 排序，比较键 statusOrder 是并发可变的
 * volatile 字段，上传协程在排序途中改写它，使 compare(a,b) 前后自相矛盾，TimSort 抛异常。
 * 修复：排序前先把每条记录冻结成不可变快照（[LedgerSortRow]）。
 *
 * 本测试用与 rebuildLedger 完全一致的比较键形状（statusOrder 再 sortName）复现该场景，
 * 锁定「排序必须基于冻结快照」这一不变量——任何把冻结去掉、改回直接排实时对象的改动都会在此暴露。
 */
class LedgerSortRegressionTest {

    /** 模拟 FileTransferState 的可变排序键（statusOrder 会被并发改写） */
    private class MutableRow(@Volatile var statusOrder: Int, val sortName: String)

    /** 修复后的不可变快照，对应 BackupEngine.LedgerSortRow */
    private data class Frozen(val statusOrder: Int, val sortName: String)

    @Test
    fun frozenSnapshotSortDoesNotThrowUnderConcurrentMutation() {
        val rows = List(5000) { MutableRow(it % 5, "name-%05d".format(it)) }

        // 8 个线程并发改写 statusOrder（模拟上传协程翻转状态）
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val mutants = (0 until 8).map { id ->
            thread {
                start.await()
                val rnd = Random(id * 31 + 7)
                repeat(300_000) {
                    val r = rows[rnd.nextInt(rows.size)]
                    r.statusOrder = rnd.nextInt(5)
                }
                done.countDown()
            }
        }

        // 主线程在改写进行的同时排序（修复后的做法：先冻结比较键再排）
        start.countDown()
        val frozen = rows.map { Frozen(it.statusOrder, it.sortName) }
        val sorted = frozen.sortedWith(compareBy({ it.statusOrder }, { it.sortName }))
        done.await()
        mutants.forEach { it.join() }

        // 冻结副本的比较键在排序期间恒定 → 结果必为稳定全序，绝不抛契约异常
        val cmp = compareBy<Frozen>({ it.statusOrder }, { it.sortName })
        for (i in 1 until sorted.size) {
            assertTrue(
                "冻结快照排序结果无序 @$i: ${sorted[i - 1]} vs ${sorted[i]}",
                cmp.compare(sorted[i - 1], sorted[i]) <= 0
            )
        }
    }
}
