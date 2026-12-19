package app.pwhs.tv.advanced

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log

/**
 * 只读探针：直连车机自己的 Visteon 车辆服务（`com.visteon.vehicle.service/.VehicleService`），
 * 走它导出的 binder 池拿“真实车况”，全程只调用 get*，不调用任何 set*，不改车机任何状态。
 *
 * 为什么走这条路：`car_service` 的 VHAL 在本机是“半空壳”——车外温度 0x11600703 恒为 25.0（timestamp=0）、
 * 里程 0x11600204 恒为 0，而车机桌面小组件却能显示 47220.5 km。真实数据显然走 Visteon 私有链路
 * （com.visteon.vehicle.sdk.*，663 个类）。反编译 `VehicleService.apk` 后确认：
 *
 *  - 服务 exported=true 且**没有** android:permission ⇒ 第三方 App 可直接 bind；
 *  - bound binder = IBinderPool，descriptor `com.visteon.vehicle.sdk.IBinderPool`，事务 1 = queryBinder(int code)；
 *  - BinderCode：HVAC=1、SEAT=3、CAR_DRIVE=11、VEHICLE_INFO=12、CARCONFIG=15 …
 *  - IVehicleInfoBinder（descriptor `com.visteon.vehicle.sdk.info.IVehicleInfoBinder`）getter 事务号：
 *      28=getOdometerValue、37=getSpeedValue、36=getGearStatus、33=getFuelLevelValue、
 *      31=getRemainingMileageValue、29=getAverageSpeedValue、30=getAverageFuelConValue、32=getDrivingTimeValue
 *  - 每个 getter 首参是调用方包名（SDK 里传 VehicleSdk.getPackName()），出参是 Parcelable `VehicleResult`；
 *    VehicleResult 的 parcel 顺序：int value、boolean grayStatus、double dValue、String key。
 *
 * 说明：这套接口里**没有**车外温度方法。本探针的目的是就地验证“Visteon 链路是否有真值”，
 * 从而判断温度是否也只能走另一条（例如腾讯 wecar 侧）链路。
 */
object VisteonProbe {

    private const val TAG = "CarTools"

    private const val SVC_PKG = "com.visteon.vehicle.service"
    private const val SVC_CLS = "com.visteon.vehicle.service.VehicleService"
    private const val EXTRA_CLIENT_KEY = "CLIENT_SERVICE_CLASS_KEY"

    private const val D_POOL = "com.visteon.vehicle.sdk.IBinderPool"
    private const val D_INFO = "com.visteon.vehicle.sdk.info.IVehicleInfoBinder"

    private const val TX_POOL_QUERY = 1
    private const val CODE_INFO = 12

    /** getter 名 -> (事务号, 出参 VehicleResult 个数)；全部为只读方法。 */
    private val INFO_GETTERS = listOf(
        Getter("getOdometerValue", 28, 2),
        Getter("getRemainingMileageValue", 31, 2),
        Getter("getSpeedValue", 37, 1),
        Getter("getGearStatus", 36, 1),
        Getter("getFuelLevelValue", 33, 1),
        Getter("getAverageSpeedValue", 29, 2),
        Getter("getAverageFuelConValue", 30, 2),
        Getter("getDrivingTimeValue", 32, 1),
    )

    private data class Getter(val name: String, val tx: Int, val outs: Int)

    @Volatile
    private var running = false

    private var connection: ServiceConnection? = null

    /** 触发一次探针；已在跑则忽略。结果只落日志（logcat -s CarTools）。 */
    fun probe(context: Context) {
        if (running) {
            Log.i(TAG, "Visteon 探针已在运行，忽略重复触发")
            return
        }
        running = true
        val app = context.applicationContext
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                Log.i(TAG, "Visteon 服务已连上：$name")
                if (binder == null) {
                    finish(app)
                    return
                }
                // 绑定回调在 binder 线程池，丢到主线程做 Parcel 调用更稳
                Handler(Looper.getMainLooper()).post {
                    runCatching { scan(app, binder) }
                        .onFailure { Log.w(TAG, "Visteon 探针异常：${it.javaClass.simpleName}: ${it.message}") }
                    finish(app)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Log.w(TAG, "Visteon 服务断开：$name")
                running = false
            }
        }
        connection = conn

        val intent = Intent().apply {
            component = ComponentName(SVC_PKG, SVC_CLS)
            putExtra(EXTRA_CLIENT_KEY, app.packageName + "/" + VisteonProbe::class.java.name)
        }
        val ok = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "bind Visteon 服务抛异常：${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(false)
        Log.i(TAG, "bind Visteon 服务：$SVC_PKG/$SVC_CLS -> $ok")

        if (!ok) {
            running = false
            return
        }
        // 兜底超时：8s 没连上就收摊，避免占用 bind
        Handler(Looper.getMainLooper()).postDelayed({
            if (running) {
                Log.w(TAG, "Visteon 服务 8s 内未连上，放弃本次探针")
                finish(app)
            }
        }, 8_000)
    }

    private fun finish(context: Context) {
        connection?.let { c -> runCatching { context.unbindService(c) } }
        connection = null
        running = false
    }

    private fun scan(context: Context, pool: IBinder) {
        // 1) 池里有哪些 binder（只 query，不调用业务方法）
        val available = StringBuilder()
        for (code in 0..24) {
            val b = queryBinder(pool, code)
            if (b != null) available.append(code).append(',')
        }
        Log.i(TAG, "Visteon binder 池可用 code：[${available.toString().trimEnd(',')}]")

        val info = queryBinder(pool, CODE_INFO)
        if (info == null) {
            Log.w(TAG, "Visteon VEHICLE_INFO(12) binder 不可用，跳过车况读取")
            return
        }

        // 2) 逐个只读 getter
        for (g in INFO_GETTERS) {
            val line = callGetter(context, info, g)
            Log.i(TAG, "Visteon $line")
        }
    }

    /** 事务调用，返回可读的一行结果。 */
    private fun callGetter(context: Context, binder: IBinder, g: Getter): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(D_INFO)
            data.writeString(context.packageName)
            val ok = binder.transact(g.tx, data, reply, 0)
            if (!ok) return "${g.name} -> transact 返回 false"
            val rawHex = runCatching { hex(reply.marshall(), 160) }.getOrDefault("<不可读>")
            Log.i(TAG, "Visteon ${g.name} raw=$rawHex")
            reply.readException()

            // 现场解码出来的真实布局：readException 之后先是返回码（2000=成功），
            // 然后每个出参：presence(int) + value(int) + gray(int) + dValue(double) + key(String)
            val retCode = reply.readInt()
            val parts = ArrayList<String>(g.outs)
            for (i in 0 until g.outs) {
                val present = reply.readInt()
                if (present == 0) {
                    parts.add("null")
                    continue
                }
                val value = reply.readInt()
                val gray = reply.readInt() != 0
                val dValue = reply.readDouble()
                val key = reply.readString()
                parts.add("value=$value dValue=$dValue gray=$gray key=$key")
            }
            return "${g.name}(ret=$retCode) -> ${parts.joinToString(" ; ")}"
        } catch (t: Throwable) {
            val hex = runCatching { hex(reply.marshall()) }.getOrDefault("<不可读>")
            return "${g.name} -> 解析失败 ${t.javaClass.simpleName}: ${t.message} | reply=$hex"
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun queryBinder(pool: IBinder, code: Int): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(D_POOL)
            data.writeInt(code)
            if (!pool.transact(TX_POOL_QUERY, data, reply, 0)) return null
            reply.readException()
            reply.readStrongBinder()
        } catch (t: Throwable) {
            Log.d(TAG, "queryBinder($code) 失败：${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun hex(bytes: ByteArray, limit: Int = 96): String {
        val n = minOf(bytes.size, limit)
        val sb = StringBuilder(n * 2)
        for (i in 0 until n) sb.append(String.format("%02x", bytes[i]))
        return if (bytes.size > limit) "$sb…(${bytes.size}B)" else sb.toString()
    }
}
