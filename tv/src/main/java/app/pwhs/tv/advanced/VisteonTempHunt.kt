package app.pwhs.tv.advanced

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log

/**
 * 温度追猎（只读实验，不改车机）：
 * 在 Visteon 车辆服务上注册 `IDataChangeCallback`，用若干候选 key 试探它是否会推送温度类数据。
 *
 * 依据：`VehicleService.apk` 反编译得到
 *  - 回调接口 `com.visteon.vehicle.sdk.IDataChangeCallback`，唯一方法
 *      onDataChange(String key, int flag, List<VehicleResult>)  事务 1
 *  - `IVehicleInfoBinder.registerDataChangeCallback(String, IDataChangeCallback)` 事务 1
 *  - `IHvacBinder.registerDataChangeCallback(String, IDataChangeCallback)` 事务 1
 * 也就是说注册 key 由调用方给，服务端按 key 回推。这里把所有可能的温度 key 都注册一遍，
 * 只要有一条推送回来，就说明温度能通过回调拿到；20s 内什么都没有，就说明这条路也不通。
 *
 * 触发：adb shell am broadcast -a app.pwhs.cartools.TEMPHUNT
 */
object VisteonTempHunt {

    private const val TAG = "CarTools"

    private const val SVC_PKG = "com.visteon.vehicle.service"
    private const val SVC_CLS = "com.visteon.vehicle.service.VehicleService"
    private const val EXTRA_CLIENT_KEY = "CLIENT_SERVICE_CLASS_KEY"

    private const val D_POOL = "com.visteon.vehicle.sdk.IBinderPool"
    private const val D_INFO = "com.visteon.vehicle.sdk.info.IVehicleInfoBinder"
    private const val D_HVAC = "com.visteon.vehicle.sdk.hvac.IHvacBinder"
    private const val D_CB = "com.visteon.vehicle.sdk.IDataChangeCallback"

    private const val TX_POOL_QUERY = 1
    private const val TX_REGISTER = 1
    private const val CODE_HVAC = 1
    private const val CODE_INFO = 12

    /** 所有在反汇编里见过的温度相关名字，全注册一遍。 */
    private val CANDIDATE_KEYS = listOf(
        "ENV_OUTSIDE_TEMPERATURE",
        "OUTSIDE_TEMPERATURE",
        "OutsideTemperature",
        "outsideTemperature",
        "IVI_AMBIENT_Temp",
        "AMBIENT_AIR_TEMPERATURE",
        "ID_OUTSIDE_AIR_TEMP",
        "HVAC_TEMPERATURE_CURRENT",
        "HVAC_TEMPERATURE_SET",
        "TEMPERATURE",
        "TEMPERATURE_OUTSIDE",
        "EXT_TEMPERATURE",
        "OUT_TEMP",
    )

    @Volatile
    private var running = false

    private var connection: ServiceConnection? = null
    private val callbacks = ArrayList<IBinder>()

    fun start(context: Context) {
        if (running) {
            Log.i(TAG, "温度追猎已在跑，忽略重复触发")
            return
        }
        running = true
        val app = context.applicationContext
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) {
                    finish(app)
                    return
                }
                Handler(Looper.getMainLooper()).post {
                    runCatching { hunt(app, binder) }
                        .onFailure { Log.w(TAG, "温度追猎异常：${it.javaClass.simpleName}: ${it.message}") }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Log.w(TAG, "温度追猎：服务断开")
                running = false
            }
        }
        connection = conn
        val intent = Intent().apply {
            component = ComponentName(SVC_PKG, SVC_CLS)
            putExtra(EXTRA_CLIENT_KEY, app.packageName + "/" + VisteonTempHunt::class.java.name)
        }
        val ok = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        Log.i(TAG, "温度追猎 bind=$ok")
        if (!ok) {
            running = false
            return
        }
        // 给服务 20s 观察窗口，之后解绑收摊
        Handler(Looper.getMainLooper()).postDelayed({
            Log.i(TAG, "温度追猎窗口结束：共收到 ${callbacks.size} 个回调对象、推送见上方日志")
            finish(app)
        }, 20_000L)
    }

    private fun finish(context: Context) {
        connection?.let { c -> runCatching { context.unbindService(c) } }
        connection = null
        running = false
    }

    private fun hunt(context: Context, pool: IBinder) {
        val targets = listOf(CODE_INFO to D_INFO, CODE_HVAC to D_HVAC)
        for ((code, descriptor) in targets) {
            val binder = queryBinder(pool, code) ?: continue
            for (key in CANDIDATE_KEYS) {
                val cb = Callback(key)
                callbacks.add(cb)
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(descriptor)
                    data.writeString(key)
                    data.writeStrongBinder(cb)
                    val ok = binder.transact(TX_REGISTER, data, reply, 0)
                    reply.readException()
                    Log.i(TAG, "温度追猎：已注册 key=$key -> ${descriptor.substringAfterLast('.')} ok=$ok")
                } catch (t: Throwable) {
                    Log.w(TAG, "温度追猎：注册 key=$key 失败 ${t.javaClass.simpleName}: ${t.message}")
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            }
        }
    }

    /** 服务端回推数据的接收端；只读数据、只记日志，不做任何业务动作。 */
    private class Callback(private val label: String) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 1) {
                val hex = runCatching { data.marshall().joinToString("") { "%02x".format(it) } }.getOrDefault("")
                runCatching {
                    data.enforceInterface(D_CB)
                    val key = data.readString()
                    val flag = data.readInt()
                    Log.i(TAG, "★温度追猎收到推送：注册key=$label 回推key=$key flag=$flag raw=$hex")
                }.onFailure {
                    Log.i(TAG, "★温度追猎收到推送（无法解析）：注册key=$label raw=$hex")
                }
                return true
            }
            return super.onTransact(code, data, reply, flags)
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
            Log.d(TAG, "温度追猎 queryBinder($code) 失败：${t.message}")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
