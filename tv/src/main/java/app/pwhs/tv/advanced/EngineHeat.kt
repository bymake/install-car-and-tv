package app.pwhs.tv.advanced

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log

/**
 * 发动机转速 + 座椅加热联动执行（照 base.apk `EngineHeat` / `VehicleCameraConfig`）。
 *
 * 转速（不走 Visteon SDK，直接打 car_service 的 shell 通道）：
 *  1. 反射 `android.os.ServiceManager.getService("car_service")` 拿 IBinder
 *  2. shellGetProperty(0x2141a002)：造 3 组 pipe，transact(SHELL_COMMAND_TRANSACTION = 0x5F434D44)
 *       writeFileDescriptor(in) ×1、out ×1、err ×1
 *       writeStringArray(["get-property-value", "2141a002", "0"])
 *       writeStrongBinder(null)（ShellCallback 为空）+ ResultReceiver
 *     然后从 out/err 的 pipe 读全部输出文本
 *  3. parseInt32(text)：正则 `int32Values:\s*\[([^\]]*)]` → 按逗号切 → 逐个 parseInt
 *  4. 取 a[12]（该属性 25 个 int = 5 槽 × 5 字段：id[0..4] position[5..9] digitalData[10..14] dynData[15..19] unit[20..24]，
 *     12 = 10 + 2 → 第 3 槽 digitalData = 转速 rpm）
 *
 * 联动规则（照 base.apk EngineHeat.watchLoop）：
 *  轮询 1000ms 读一次 rpm；高级页滑动开关开启时：
 *  rpm ≥ 400 且持续 5s → SeatHeat.setDisplay(engineHeatLevel)（1/2/3 档，走车机座椅加热开关）
 *  滑动开关关闭 → 不执行；转速掉回 < 400（熄火/断电）才允许下一次性通电周期再触发。
 */
object EngineHeat {

    private const val TAG = "CarTools"

    const val PROP_ENGINE_RPM_VENDOR = 0x2141a002
    private const val RPM_INDEX = 12
    private const val RPM_THRESHOLD = 400f
    private const val HOLD_MS = 5000L

    private const val SHELL_COMMAND_TRANSACTION = 0x5F434D44

    private val INT32_RE = Regex("int32Values:\\s*\\[([^\\]]*)]")

    // ------------------------------------------------------------------
    // 转速
    // ------------------------------------------------------------------

    private fun carServiceBinder(): IBinder? = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val m = sm.getMethod("getService", String::class.java)
        m.invoke(null, "car_service") as? IBinder
    }.onFailure {
        Log.w(TAG, "读 car_service binder 失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

    /**
     * 走 car_service 的 shellCommand 执行 `cmd car_service <args...>`，返回 stdout+stderr 文本。
     * 3 组 pipe：stdin/stdout/stderr；命令结果由 pipe 返回，ResultReceiver 仅占位。
     */
    private fun shellCarService(args: Array<String>): String? {
        val binder = carServiceBinder() ?: return null
        val inPipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
        val outPipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
        val errPipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            // stdin 立刻 EOF（该命令不读 stdin）
            runCatching { inPipe[1].close() }
            // 照 base.apk transactShell：直接写 3 个 fd（不写 interfaceToken）
            try {
                data.writeFileDescriptor(inPipe[0].fileDescriptor)
                data.writeFileDescriptor(outPipe[1].fileDescriptor)
                data.writeFileDescriptor(errPipe[1].fileDescriptor)
                data.writeStringArray(args)
                data.writeStrongBinder(null) // ShellCallback 为空
                val rr = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, resultData: Bundle?) = Unit
                }
                rr.writeToParcel(data, 0)
                val ok = binder.transact(SHELL_COMMAND_TRANSACTION, data, reply, 0)
                if (!ok) Log.w(TAG, "car_service shell transact 返回 false")
                runCatching { reply.readException() }
                    .onFailure { Log.w(TAG, "car_service shell reply 异常：${it.javaClass.simpleName}: ${it.message}") }
            } finally {
                // 关键：Parcel 会 dup 写入的 fd，必须先回收 data/reply 释放写端，
                // 否则后面读 stdout pipe 永远等不到 EOF（base.apk 在 transactShell 返回前就 recycle）。
                reply.recycle()
                data.recycle()
            }
            // 关掉本进程持有的写端/无用的读端，读端才能看到 EOF
            runCatching { outPipe[1].close() }
            runCatching { errPipe[1].close() }
            runCatching { inPipe[0].close() }
            val out = readAll(outPipe[0])
            val err = readAll(errPipe[0])
            if (err.isNotBlank()) Log.d(TAG, "car_service shell stderr: ${err.take(300)}")
            return out.ifBlank { err }.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            Log.w(TAG, "car_service shell 调用失败：${t.javaClass.simpleName}: ${t.message}")
            runCatching { inPipe[0].close() }; runCatching { inPipe[1].close() }
            runCatching { outPipe[0].close() }; runCatching { outPipe[1].close() }
            runCatching { errPipe[0].close() }; runCatching { errPipe[1].close() }
            return null
        } finally {
            runCatching { inPipe[0].close() }; runCatching { inPipe[1].close() }
            runCatching { outPipe[1].close() }; runCatching { outPipe[0].close() }
            runCatching { errPipe[1].close() }; runCatching { errPipe[0].close() }
        }
    }

    private fun readAll(pfd: ParcelFileDescriptor): String = runCatching {
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrElse {
        runCatching { pfd.close() }
        ""
    }

    /** 解析 `int32Values: [a, b, c]` → IntArray；找不到返回空数组。 */
    fun parseInt32(text: String): IntArray {
        val m = INT32_RE.find(text) ?: return IntArray(0)
        return m.groupValues[1].split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .toIntArray()
    }

    /** cmd car_service get-property-value 0x2141a002 0 → int[25]。读不到返回空数组。 */
    fun readInts(prop: Int, area: Int = 0): IntArray {
        val hex = String.format("%x", prop)
        val text = shellCarService(arrayOf("get-property-value", hex, area.toString()))
            ?: return IntArray(0)
        val arr = parseInt32(text)
        if (arr.isEmpty()) {
            Log.d(TAG, "readInts(0x$hex) 未解析到 int32Values，原始输出=${text.take(200).replace("\n", " ⏎ ")}")
        }
        return arr
    }

    /** 发动机转速（rpm）：a[12]；读不到返回 null。 */
    fun readRpm(): Float? {
        val a = readInts(PROP_ENGINE_RPM_VENDOR)
        val v = a.getOrNull(RPM_INDEX) ?: return null
        return v.toFloat()
    }

    // ------------------------------------------------------------------
    // 联动：每 1s 轮询一次（由保活服务的后台线程驱动）
    // ------------------------------------------------------------------

    @Volatile
    private var sinceMs = 0L

    @Volatile
    private var appliedThisRun = false

    /** 保活服务每秒调一次。 */
    fun pollOnce(context: Context) {
        // 高级页滑动开关关闭 → 不执行，并重置本轮累计
        if (!AdvancedPrefs.engineHeatEnabled(context)) {
            if (sinceMs != 0L) {
                Log.i(TAG, "座椅加热联动开关已关闭，重置")
            }
            sinceMs = 0L
            appliedThisRun = false
            return
        }
        val rpm = readRpm()
        val now = SystemClock.elapsedRealtime()
        if (rpm == null || rpm < RPM_THRESHOLD) {
            if (sinceMs != 0L) {
                Log.i(TAG, "转速 $rpm < ${RPM_THRESHOLD.toInt()}，通电周期结束，重置座椅加热联动")
            }
            sinceMs = 0L
            appliedThisRun = false
            return
        }
        if (sinceMs == 0L) {
            sinceMs = now
            Log.i(TAG, "rpm ${rpm.toInt()}, heat in ${HOLD_MS / 1000}s")
            return
        }
        if (!appliedThisRun && now - sinceMs >= HOLD_MS) {
            appliedThisRun = true
            Log.i(TAG, apply(context, rpm))
        }
    }

    /** 转速保持 5 秒 → 联动车机座椅加热开关，打开配置的 1/2/3 档，返回写日志用的一行结果。 */
    fun apply(context: Context, rpm: Float): String {
        if (!AdvancedPrefs.engineHeatEnabled(context)) {
            return "座椅加热联动开关关闭，不执行"
        }
        val level = AdvancedPrefs.engineHeatLevel(context).coerceIn(1, 3)
        val ok = SeatHeat.setDisplay(context, level, zone = 0)
        return "转速 ${rpm.toInt()} 保持 ${HOLD_MS / 1000} 秒，打开主驾座椅加热 ${level}档（联动车机开关）${if (ok) "成功" else "失败"}"
    }
}