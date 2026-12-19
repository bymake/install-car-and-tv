package app.pwhs.tv.advanced

/**
 * 当前可见窗口的包名集合 + 顶层包名（1:1 照车机匣 base.apk 的
 * `com.example.cartools.access.VisiblePackages` 复刻）。
 *
 * 车机匣用它判断"网易云/抖音/Auxio 是不是在前台"：
 *  - `update(next)`：无障碍服务每次窗口变化时，把当前所有可见窗口的包名刷进来；
 *  - `noteTop(pkg)`：TYPE_WINDOW_STATE_CHANGED 事件里的包名 / 窗口列表第一个包名；
 *  - `contains(pkg)`：在可见集合里 **或** 等于顶层包名；
 *  - `top()`：顶层包名。
 */
object VisiblePackages {

    @Volatile
    private var packages: Set<String> = emptySet()

    @Volatile
    private var topPackage: String? = null

    /** 最近一次真正在前台的受支持播放器（汽水音乐 / 抖音 / 网易云），供高级页按钮兜底拉起用。 */
    @Volatile
    private var lastPlayerPackage: String? = null

    /** 最近一次"播放器在最前台"的时间（elapsedRealtime）：挡住切前台瞬间 systemui 事件把 top 冲掉。 */
    @Volatile
    private var playerTopPackage: String? = null
    @Volatile
    private var playerTopAt: Long = 0L

    private val PLAYER_PACKAGES = setOf(
        MediaKeyDispatcher.PKG_LUNA,
        MediaKeyDispatcher.PKG_DOUYIN,
        MediaKeyDispatcher.PKG_NETEASE_IOT,
    )

    fun contains(packageName: String): Boolean = packages.contains(packageName) || topPackage == packageName

    fun noteTop(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        topPackage = packageName
        if (packageName in PLAYER_PACKAGES) {
            lastPlayerPackage = packageName
            playerTopPackage = packageName
            playerTopAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    fun notePlayer(packageName: String?) {
        if (!packageName.isNullOrBlank() && packageName in PLAYER_PACKAGES) lastPlayerPackage = packageName
    }

    fun lastPlayer(): String? = lastPlayerPackage

    /** 播放器是否在最近 [withinMs] 毫秒内当过前台顶层。 */
    fun recentlyTop(packageName: String, withinMs: Long): Boolean =
        playerTopPackage == packageName && android.os.SystemClock.elapsedRealtime() - playerTopAt <= withinMs

    fun top(): String? = topPackage

    fun update(next: Collection<String>) {
        packages = next.toSet()
    }
}