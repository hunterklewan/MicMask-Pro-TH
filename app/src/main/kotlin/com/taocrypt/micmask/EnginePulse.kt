package com.taocrypt.micmask

/**
 * LiteRT 天玑 NPU 的 CompiledModel.create 是一次阻塞调用（首次 10–40 s，MT6991 上首次声码器 / HuBERT 各要十几到几十秒），
 * 期间没有任何日志或进度回调。注入进程的卡死监控（InjectorService.ENGINE_STUCK_MS = 30 s，engineLock 30 s 无进展就判卡死）
 * 会把它误判成死锁，直接重启注入进程 —— 用户看到的现象就是「声码器设成 NPU，日志里却只有 NEON/ORT，还冒出一句推理加载卡住」。
 *
 * 这里在编译期间每 2 s 打一次心跳（最多 [CAP_MS]，真死锁照样能被判卡死），编译前先写一行日志说明正在编译，方便看日志确认。
 */
object EnginePulse {
    private const val CAP_MS = 180_000L

    @Volatile private var ns = 0L

    fun stampNs(): Long = ns

    fun pulse() { ns = System.nanoTime() }

    fun <T> aroundCompile(log: String, body: () -> T): T {
        if (log.isNotEmpty()) L.i(log)
        pulse()
        val t0 = System.nanoTime()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val beat = Thread({
            while (running.get()) {
                try { Thread.sleep(2000) } catch (_: InterruptedException) { return@Thread }
                if ((System.nanoTime() - t0) / 1_000_000 > CAP_MS) return@Thread
                pulse()
            }
        }, "npu-compile-pulse").apply { isDaemon = true; start() }
        try {
            return body()
        } finally {
            running.set(false)
            beat.interrupt()
            pulse()
        }
    }
}
