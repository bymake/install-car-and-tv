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

    fun contains(packageName: String): Boolean = packages.contains(packageName) || topPackage == packageName

    fun noteTop(packageName: String?) {
        if (!packageName.isNullOrBlank()) topPackage = packageName
    }

    fun top(): String? = topPackage

    fun update(next: Collection<String>) {
        packages = next.toSet()
    }
}