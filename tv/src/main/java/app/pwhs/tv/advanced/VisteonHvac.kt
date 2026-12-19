package app.pwhs.tv.advanced

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log

/**
 * Visteon 车辆服务 · 空调 / 座椅加热通道（IHvacBinder）。
 *
 * 反编译依据（VehicleService.apk → IHvacBinder$Stub$Proxy + 车机匣 base.apk VehicleCabin）：
 *  1. bindService → `com.visteon.vehicle.service/.VehicleService`（exported，无权限）
 *  2. 对 IBinderPool 调 transact(1)：writeInterfaceToken("com.visteon.vehicle.sdk.IBinderPool") + writeInt(1)
 *     → 得到 IHvacBinder（BinderCode：HVAC=1；12 是 IVehicleInfoBinder）
 *  3. tx 26 setSeatHeatVentLevel：writeInterfaceToken(D_HVAC)
 *        → writeString(pkg) → writeInt(zone) → writeInt(level) → transact(26)
 *        → reply.readException() → reply.readInt()（0 = 成功）
 *     Parcel 顺序是 zone 在前、level 在后（与 Visteon SDK 原签名 setSeatHeatVentLevel(String pkg, int zone, int level) 一致）
 *  4. tx 27 getSeatHeatVentLevel：writeInterfaceToken(D_HVAC)
 *        → writeString(pkg) → writeInt(zone) → transact(27)
 *        → reply.readException() → reply.readInt() = 线值（异常后第 1 个 int）
 *  线值换算：写 1=关、2=1档、3=2档、4=3档 → wireOf(display 0..3) = display + 1；displayOf(wire) = (wire - 1).coerceIn(0, 3)
 */
object VisteonHvac {

    private const val TAG = "CarTools"

    private const val SVC_PKG = "com.visteon.vehicle.service"
    private const val SVC_CLS = "com.visteon.vehicle.service.VehicleService"
    private const val EXTRA_CLIENT_KEY = "CLIENT_SERVICE_CLASS_KEY"

    private const val D_POOL = "com.visteon.vehicle.sdk.IBinderPool"
    private const val D_HVAC = "com.visteon.vehicle.sdk.hvac.IHvacBinder"

    private const val TX_POOL_QUERY = 1
    private const val CODE_HVAC = 1
    private const val TX_SET_SEAT_HEAT_VENT_LEVEL = 26
    private const val TX_GET_SEAT_HEAT_VENT_LEVEL = 27

    /** ensure() 等绑定的最长时间（base.apk 常量 op_16 = 500ms）。 */
    private const val WAIT_MS = 500L
    /** 绑定挂死时的重绑冷却。 */
    private const val REBIND_COOLDOWN_MS = 5000L

    private val lock = Any()

    @Volatile
    private var pool: IBinder? = null

    @Volatile
    private var hvac: IBinder? = null

    @Volatile
    private var connecting = false
    private var connectStartedAt = 0L
    private var connection: ServiceConnection? = null

    // ------------------------------------------------------------------
    // 绑定 + 取 IHvacBinder
    // ------------------------------------------------------------------

    private fun bindLocked(app: Context) {
        if (connecting && SystemClock.elapsedRealtime() - connectStartedAt < REBIND_COOLDOWN_MS) return
        connecting = true
        connectStartedAt = SystemClock.elapsedRealtime()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                Log.i(TAG, "Visteon 服务已连上（HVAC 通道）：$name")
                pool = service
                hvac = null
                connecting = false
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Log.w(TAG, "Visteon 服务断开（HVAC 通道）：$name")
                pool = null
                hvac = null
                connecting = false
            }
        }
        connection?.let { old -> runCatching { app.unbindService(old) } }
        connection = conn
        val intent = Intent().apply {
            component = ComponentName(SVC_PKG, SVC_CLS)
            putExtra(EXTRA_CLIENT_KEY, app.packageName + "/" + VisteonHvac::class.java.name)
        }
        val ok = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "bind Visteon 服务（HVAC）抛异常：${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(false)
        Log.i(TAG, "bind Visteon 服务（HVAC）：$ok")
        if (!ok) connecting = false
    }

    private fun queryHvac(poolBinder: IBinder): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(D_POOL)
            data.writeInt(CODE_HVAC)
            if (!poolBinder.transact(TX_POOL_QUERY, data, reply, 0)) return null
            reply.readException()
            reply.readStrongBinder()
        } catch (t: Throwable) {
            Log.d(TAG, "queryBinder($CODE_HVAC) 失败：${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** base 的 ensure()：已有活着的 IHvacBinder 直接用；否则 bindLocked 并最多等 500ms。 */
    private fun ensure(context: Context): IBinder? {
        hvac?.let { if (it.isBinderAlive) return it }
        synchronized(lock) {
            hvac?.let { if (it.isBinderAlive) return it }
            val app = context.applicationContext
            if (pool?.isBinderAlive != true) bindLocked(app)
            val deadline = SystemClock.uptimeMillis() + WAIT_MS
            while (true) {
                val p = pool
                if (p != null && p.isBinderAlive) {
                    val h = queryHvac(p)
                    if (h != null) {
                        hvac = h
                        return h
                    }
                }
                if (SystemClock.uptimeMillis() >= deadline) break
                try {
                    Thread.sleep(20L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // tx 26 / tx 27
    // ------------------------------------------------------------------

    /** tx 26 setSeatHeatVentLevel：level 是线值（1=关、2=1档、3=2档、4=3档），zone 0=主驾。 */
    fun setSeatHeatVentLevel(context: Context, level: Int, zone: Int = 0): Boolean {
        val binder = ensure(context) ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(D_HVAC)
            data.writeString(context.packageName)
            data.writeInt(zone)
            data.writeInt(level)
            val ok = binder.transact(TX_SET_SEAT_HEAT_VENT_LEVEL, data, reply, 0)
            if (!ok) {
                Log.w(TAG, "setSeatHeatVentLevel(zone=$zone, wire=$level) transact 返回 false")
                return false
            }
            reply.readException()
            val ret = reply.readInt()
            Log.i(TAG, "setSeatHeatVentLevel(zone=$zone, wire=$level) -> ret=$ret")
            // Visteon SDK 返回 2000 表示成功（0 也兼容），不能只看 0
            ret == 0 || ret == 2000
        } catch (t: Throwable) {
            Log.w(TAG, "setSeatHeatVentLevel 失败：${t.javaClass.simpleName}: ${t.message}")
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** tx 27 getSeatHeatVentLevel：readException 之后第 1 个 int = 线值。读不到返回 null。 */
    fun getSeatHeatVentLevel(context: Context, zone: Int = 0): Int? {
        val binder = ensure(context) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(D_HVAC)
            data.writeString(context.packageName)
            data.writeInt(zone)
            val ok = binder.transact(TX_GET_SEAT_HEAT_VENT_LEVEL, data, reply, 0)
            if (!ok) {
                Log.w(TAG, "getSeatHeatVentLevel(zone=$zone) transact 返回 false")
                return null
            }
            reply.readException()
            val wire = reply.readInt()
            Log.i(TAG, "getSeatHeatVentLevel(zone=$zone) -> wire=$wire（${SeatHeat.labelOf(SeatHeat.displayOf(wire))}）")
            wire
        } catch (t: Throwable) {
            Log.w(TAG, "getSeatHeatVentLevel 失败：${t.javaClass.simpleName}: ${t.message}")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}

/**
 * 座椅加热挡位换算 + 手动循环（1:1 照 base.apk `SeatHeat`）。
 *   display：0=关、1=1档、2=2档、3=3档
 *   wire   ：1=关、2=1档、3=2档、4=3档（= display + 1）
 */
object SeatHeat {

    private const val TAG = "CarTools"

    fun wireOf(display: Int): Int = display.coerceIn(0, 3) + 1

    fun displayOf(wire: Int): Int = if (wire <= 1) 0 else (wire - 1).coerceIn(0, 3)

    fun labelOf(display: Int): String =
        if (display <= 0) "座椅加热 关" else "座椅加热 ${display.coerceIn(1, 3)}档"

    /** 读当前主驾档位（显示值 0..3）；读不到返回 null。 */
    fun readDisplay(context: Context, zone: Int = 0): Int? =
        VisteonHvac.getSeatHeatVentLevel(context, zone)?.let { displayOf(it) }

    /** 设置主驾挡位（显示值 0..3）→ 换算成线值 1..4 写入。 */
    fun setDisplay(context: Context, display: Int, zone: Int = 0): Boolean =
        VisteonHvac.setSeatHeatVentLevel(context, wireOf(display), zone)

    /**
     * base 的 cycle()：读当前档 → (display + 1) % 4 → 写回，返回 Toast 文案
     * （0 显示“座椅加热 关”，1~3 显示“座椅加热 N档”）。
     */
    fun cycle(context: Context, zone: Int = 0): String {
        val curWire = VisteonHvac.getSeatHeatVentLevel(context, zone)
            ?: return "座椅加热档位读取失败（Visteon 服务未连接）"
        val curDisplay = displayOf(curWire)
        val nextDisplay = (curDisplay + 1) % 4
        val ok = VisteonHvac.setSeatHeatVentLevel(context, wireOf(nextDisplay), zone)
        Log.i(TAG, "座椅加热档位循环：$curDisplay -> $nextDisplay（wire=${wireOf(nextDisplay)}）ok=$ok")
        return if (ok) labelOf(nextDisplay) else "座椅加热档位设置失败"
    }
}