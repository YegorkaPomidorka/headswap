package com.yegorkapomidorka.headswap.dex

import android.content.ComponentName
import android.content.Intent

/**
 * 高德地图内置车机界面的接驳（并行于上游的手机版路径，默认不启用，由设置里的「高德界面」开关决定）。
 *
 * 启动 com.autonavi.map.activity.UcarMapActivity，并带上它唯一识别的三个 extra
 * （来自反编译 17.03.0.2008 的方法 u(Intent)）：
 *
 *   isUcarMode             (boolean) — 唯一门禁：为 false 时其余全部不生效；这条链路里没有签名或包名校验。
 *   screenMode             (int)     — 1 = 完整主页界面，2 = 只留地图、导航收进卡片。
 *   isActivityMetricsFirst (boolean) — 建 surface 之前还是之后读取窗口度量。
 *
 * 注意：UcarMapActivity 没有 LAUNCHER 的 intent-filter，只能作为显式组件启动，因此这条路径要跳过
 * 「组件必须在启动器列表里」的校验。它是长期维护的组件（多代高德都是同一个类名和同一组 extra），
 * 不是调试入口；但类名一旦变化，调用方会用 [isCarUiAvailable] 探测并退回上游手机版路径。
 */
internal object UcarBind {
    const val PKG = "com.autonavi.minimap"
    const val CAR_ACT = "com.autonavi.map.activity.UcarMapActivity"

    /** 全屏导航窗口（NAVI 键、展开后的卡片）：完整主页，带搜索、巡航、路线入口。 */
    const val MODE_FULL = 1

    /** 小窗（卡片、桌面小窗）：只留地图，没有本地控件。 */
    const val MODE_CARD = 2

    /** 任意高德入口（手机界面或车机界面）：按包名判定，此处的类名还是启动器目录里的手机版入口。 */
    fun isAmap(component: ComponentName): Boolean = component.packageName == PKG

    fun isCarShell(packageName: String, className: String): Boolean =
        packageName == PKG && className == CAR_ACT

    /** 三个参数一次写齐；screenMode 按窗口角色给（0 = 不设置，保持默认 1）。 */
    fun apply(intent: Intent, screenMode: Int) {
        intent.putExtra("isUcarMode", true)
        intent.putExtra("screenMode", if (screenMode > 0) screenMode else MODE_FULL)
        intent.putExtra("isActivityMetricsFirst", true)
    }
}
