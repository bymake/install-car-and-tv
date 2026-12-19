package app.pwhs.tv.advanced

import android.content.Context
import android.util.Log

/**
 * 车况直读：通过反射访问 android.car.CarPropertyManager，读车机 VHAL 的真实车外温度与转速。
 *
 * 为什么用反射：android.car 是车机上的系统 jar，不随普通 App 一起编译分发；
 * 用反射可避免把 SDK 私有 jar 打进依赖，同时在没有 android.car 的设备上自动降级（返回空读数）。
 *
 * 权限（本机均为 normal 级，清单声明即授予）：CAR_EXTERIOR_ENVIRONMENT / CAR_POWERTRAIN。
 *
 * 温度属性候选（按优先级试，命中即返回）：
 *  - 0x2E23BFC   供应商自定义温度（现场给出，本机 HAL 报 not supported）
 *  - 0x1787BDB1  供应商自定义温度（现场给出，本机 HAL 报 not supported）
 *  - 0x11600703  ENV_OUTSIDE_TEMPERATURE（Android 标准车外温度，本机唯一有值）
 */
object CarSignals {

    private const val TAG = "CarTools"

    /** 供应商自定义温度属性（现场核对过的地址）。 */
    const val PROP_VENDOR_TEMP_1 = 0x2E23BFC
    const val PROP_VENDOR_TEMP_2 = 0x1787BDB1

    /** Android 标准车外温度。 */
    const val PROP_ENV_OUTSIDE_TEMPERATURE = 0x11600703

    /** Android 标准发动机转速（rpm）。 */
    const val PROP_ENGINE_RPM = 0x11600305

    private val TEMP_CANDIDATES = intArrayOf(
        PROP_VENDOR_TEMP_1,
        PROP_VENDOR_TEMP_2,
        PROP_ENV_OUTSIDE_TEMPERATURE,
    )

    /**
     * 一次车况读数。
     * @param value 读数；null = 读不到（无车机服务/无权限/属性未上报）
     * @param timestamp VHAL 侧时间戳（毫秒，SystemClock 基准）。0 表示该属性自启动以来从未被 HAL 写入过，
     *                  即“有默认值但没实时刷新”，UI 需要据此区分实时值与静态占位值。
     */
    data class Signal(val value: Float?, val timestamp: Long, val propId: Int) {
        /** 有值且 HAL 真的写过（timestamp > 0）才算实时读数。 */
        val isLive: Boolean get() = value != null && timestamp > 0L
    }

    private var carInstance: Any? = null

    private fun car(context: Context): Any? {
        carInstance?.let { return it }
        return runCatching {
            val carClass = Class.forName("android.car.Car")
            val create = carClass.getMethod("createCar", Context::class.java)
            val car = create.invoke(null, context.applicationContext)
            // Android 11 起 createCar 只是拿到代理，必须 connect 才能读到属性
            runCatching {
                val connected = carClass.getMethod("isConnected").invoke(car) as? Boolean
                if (connected == false) carClass.getMethod("connect").invoke(car)
            }.onFailure { Log.d(TAG, "Car.connect 调用跳过：${it.message}") }
            car?.also { carInstance = it }
        }.onFailure { Log.w(TAG, "android.car 不可用：${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
    }

    /** 读一个 float 型车辆属性，连同 HAL 时间戳一起返回。 */
    private fun readProperty(context: Context, propId: Int): Signal {
        val empty = Signal(null, 0L, propId)
        val car = car(context) ?: return empty
        return runCatching {
            val manager = car.javaClass
                .getMethod("getCarManager", String::class.java)
                .invoke(car, "property") ?: return empty
            val propertyValue = readValueObject(manager, propId) ?: return empty
            val value = (propertyValue.javaClass.getMethod("getValue").invoke(propertyValue) as? Number)?.toFloat()
            val ts = runCatching {
                propertyValue.javaClass.getMethod("getTimestamp").invoke(propertyValue) as? Long
            }.getOrNull() ?: 0L
            Signal(value, ts, propId)
        }.onFailure {
            val cause = it.cause
            Log.w(
                TAG,
                "读取属性 0x${Integer.toHexString(propId)} 失败：" +
                    "${it.javaClass.simpleName}: ${it.message} / cause=" +
                    "${cause?.javaClass?.simpleName}: ${cause?.message}",
            )
        }.getOrDefault(empty)
    }

    /** 先试 API 30 的 getProperty(Class,int,int)，失败再试 getProperty(int,int)。 */
    private fun readValueObject(manager: Any, propId: Int): Any? =
        readViaClassOverload(manager, propId) ?: readViaIntOverload(manager, propId)

    private fun readViaClassOverload(manager: Any, propId: Int): Any? = runCatching {
        val method = manager.javaClass.getMethod(
            "getProperty",
            Class::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        method.invoke(manager, Float::class.javaObjectType, propId, 0)
    }.onFailure {
        Log.d(TAG, "getProperty(Class) 0x${Integer.toHexString(propId)} 不可用：${it.cause?.message ?: it.message}")
    }.getOrNull()

    private fun readViaIntOverload(manager: Any, propId: Int): Any? = runCatching {
        val method = manager.javaClass.getMethod(
            "getProperty",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        method.invoke(manager, propId, 0)
    }.onFailure {
        Log.d(TAG, "getProperty(int) 0x${Integer.toHexString(propId)} 不可用：${it.cause?.message ?: it.message}")
    }.getOrNull()

    /** 车外温度（摄氏度）：逐个试候选属性，命中合理区间（-40~85°C）就返回。 */
    fun readOutsideTemperatureSignal(context: Context): Signal {
        for (id in TEMP_CANDIDATES) {
            val signal = readProperty(context, id)
            val value = signal.value ?: continue
            if (value.isNaN() || value < -40f || value > 85f) {
                Log.w(TAG, "属性 0x${Integer.toHexString(id)} 值 $value 超出合理温度区间，跳过")
                continue
            }
            Log.i(
                TAG,
                "车外温度来自 0x${Integer.toHexString(id)} = $value°C (timestamp=${signal.timestamp})",
            )
            return signal
        }
        return Signal(null, 0L, PROP_ENV_OUTSIDE_TEMPERATURE)
    }

    /** 只要温度数值的便捷入口（读不到返回 null）。 */
    fun readOutsideTemperature(context: Context): Float? =
        readOutsideTemperatureSignal(context).value

    /**
     * 发动机转速（rpm）。
     * 优先走 Visteon 私有属性 0x2141a002（car_service shell：get-property-value → int32Values[12]）；
     * 读不到再退回 Android 标准属性 0x11600305（本机实测一直是「未上报」）。
     */
    fun readEngineRpmSignal(context: Context): Signal {
        val vendor = runCatching { EngineHeat.readRpm() }.getOrNull()
        if (vendor != null && !vendor.isNaN() && vendor >= 0f && vendor <= 12_000f) {
            Log.i(TAG, "转速 = $vendor rpm（car_service 属性 0x${Integer.toHexString(EngineHeat.PROP_ENGINE_RPM_VENDOR)}[12]）")
            return Signal(vendor, android.os.SystemClock.uptimeMillis(), EngineHeat.PROP_ENGINE_RPM_VENDOR)
        }
        val signal = readProperty(context, PROP_ENGINE_RPM)
        val value = signal.value ?: return signal
        if (value.isNaN() || value < 0f || value > 12_000f) {
            Log.w(TAG, "转速 $value 超出合理区间，按读不到处理")
            return Signal(null, signal.timestamp, PROP_ENGINE_RPM)
        }
        Log.i(TAG, "转速 = $value rpm (timestamp=${signal.timestamp})")
        return signal
    }

    fun readEngineRpm(context: Context): Float? = readEngineRpmSignal(context).value

    /** 诊断信息：每个候选属性的原始读数，便于现场定位到底哪个地址有值。 */
    fun diagnose(context: Context): String {
        if (car(context) == null) return "android.car 不可用（非车机或非 Android Automotive）"
        val temp = TEMP_CANDIDATES.joinToString(" | ") { id ->
            val s = readProperty(context, id)
            "0x${Integer.toHexString(id)}=${s.value?.toString() ?: "N/A"}@${s.timestamp}"
        }
        val rpm = readProperty(context, PROP_ENGINE_RPM)
        return "$temp | RPM=${rpm.value?.toString() ?: "N/A"}@${rpm.timestamp}"
    }
}
