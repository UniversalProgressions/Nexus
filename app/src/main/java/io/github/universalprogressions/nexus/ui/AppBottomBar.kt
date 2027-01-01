package io.github.universalprogressions.nexus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.universalprogressions.nexus.Route

/**
 * 应用底部的常驻导航。
 *
 * ## 为什么控制放在下面
 *
 * 手机是单手设备：拇指的舒适区在屏幕下半部，顶栏只适合放**只读信息**
 * （标题、地址、计数）。之前库页把入口按钮塞在标题右边，除了难够，
 * 还把标题挤掉了一半。
 *
 * ## 为什么最左边留给信息
 *
 * 大屏手机上，底栏最左那一格是右手拇指最难够到的位置 —— 要张开手掌。
 * 把一个**不需要点**的东西放在那儿，正好把四个真正的入口推到中间偏右，
 * 既没有浪费空间，也不用为了一个点不到的按钮较劲。
 *
 * ## 为什么是四个入口
 *
 * 「本地」和「Danbooru」原本是两个标签，但它们只是「导入」的两种形态，
 * 不是两个平级功能。合并成一个「导入」入口，点进去再选，语义更准，
 * 也正好空出一格给左边的状态区。
 */
enum class AppTab(val label: String) {

    Library("库"),
    Collect("采集"),
    Import("导入"),
    Storage("存储");

    val icon: ImageVector
        get() = when (this) {
            Library -> Icons.Default.Collections
            Collect -> Icons.Default.TravelExplore
            Import -> Icons.Default.Download
            Storage -> Icons.Default.Storage
        }
}

/**
 * 这个标签页对应的路由。
 *
 * `null` 表示「库」——它是栈底，不需要额外压栈。
 */
fun AppTab.route(): Route? = when (this) {
    AppTab.Library -> null
    AppTab.Collect -> Route.Collect()
    AppTab.Import -> Route.ImportHome
    AppTab.Storage -> Route.Storage
}

/**
 * 当前屏幕属于哪个标签页。
 *
 * 导入的两条支线（本地登记、Danbooru 链接）都算「导入」——
 * 否则钻进其中一条，底栏就没有高亮项了。
 *
 * `null` 表示不是标签页（详情、查看器），此时不该显示底部栏 ——
 * 那两个屏幕是「从库里钻进去」的，留着导航栏只会让人误以为还能横向切换。
 */
fun tabOf(route: Route): AppTab? = when (route) {
    is Route.Library, Route.Pools, Route.Assets -> AppTab.Library
    is Route.Collect -> AppTab.Collect
    Route.ImportHome, Route.Import, Route.LocalImport, is Route.NhentaiDirect, Route.EhentaiDirect,
    is Route.PixivDirect, Route.DownloadQueue,
    is Route.DanbooruImport -> AppTab.Import
    Route.Authors, is Route.Author -> AppTab.Library
    Route.Storage -> AppTab.Storage
    is Route.Detail, is Route.Series, is Route.Viewer, is Route.PoolDetail, is Route.PoolViewer,
    Route.Favorites, is Route.FavoriteEdit, is Route.AuthorMatch -> null
}

/**
 * 底栏最左那格显示什么。
 *
 * @param alert 为 true 时用警示色：说明有一个**用户需要处理**的状态。
 */
@Immutable
data class BottomBarStatus(
    val label: String,
    val alert: Boolean = false,
)

/**
 * 左下角那格显示什么。
 *
 * 优先级是**从「用户此刻最需要知道」往下排**：
 *
 * 1. **后台有活**：下载/做种在跑，这是这一格最该反映的实时状态；
 * 2. **权限掉了**：静默故障，不提示的话应用看着正常、实际读写全失败；
 * 3. **剩余空间**：一切正常时的常态信息，容量就是这个「手机节点」的体量。
 *
 * 纯函数，便于单测 —— 优先级排错的话，用户会看到「有任务在跑却显示容量」。
 */
fun statusOf(
    backgroundTasks: Int,
    hasAllFilesPermission: Boolean,
    freeBytes: Long,
): BottomBarStatus = when {
    backgroundTasks > 0 -> BottomBarStatus(label = "任务 $backgroundTasks")
    !hasAllFilesPermission -> BottomBarStatus(label = "权限", alert = true)
    else -> BottomBarStatus(label = capacityLabel(freeBytes))
}

@Composable
fun AppBottomBar(
    current: AppTab?,
    onSelect: (AppTab) -> Unit,
    status: BottomBarStatus,
) {
    NavigationBar {
        // 非交互格：不响应点击，不参与选中态。
        // `weight` 必须在 RowScope 里施加，所以由这里传进去。
        StatusSlot(status, Modifier.weight(1f))
        AppTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == current,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = {
                    Text(
                        text = tab.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                alwaysShowLabel = true,
            )
        }
    }
}

/** 最左边那格：只显示状态，不可点。 */
@Composable
private fun StatusSlot(status: BottomBarStatus, modifier: Modifier = Modifier) {
    val color = if (status.alert) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    // ⚠️ 这里**不要**加 `fillMaxHeight()`。
    //
    // `NavigationBar` 的行高是靠子项撑出来的（它自身没有固定高度），
    // 一个带 weight 的子项再用 fillMaxHeight 会拿到「整屏可用高度」，
    // 于是底栏被量成几百 dp 高，Scaffold 把内容整体顶出屏幕 ——
    // 真机上表现为「只有一条栏悬在屏幕中间，页面全白」。
    //
    // 底色 + 圆角：让它看起来像一块**信息牌**而不是第五个按钮。
    // 只靠"不可点"区分不够 —— 用户看不出哪个能点，但看得出哪个长得不一样。
    Column(
        modifier = modifier
            .padding(horizontal = 6.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (status.alert) Icons.Default.Warning else Icons.Default.SdCard,
            contentDescription = null,
            tint = color,
        )
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 字节数 → 底栏用的短标签。
 *
 * 大字优先：底栏一格只有 80dp 宽，`128G` 比 `128.4 GB` 活得下来。
 */
fun capacityLabel(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val gb = bytes / (1L shl 30)
    if (gb >= 100) return "${gb}G"
    if (gb >= 1) {
        // 100G 以下保留一位小数，否则 5G 和 5.9G 看不出差别
        val tenth = (bytes % (1L shl 30)) * 10 / (1L shl 30)
        return if (tenth == 0L) "${gb}G" else "$gb.${tenth}G"
    }
    val mb = bytes / (1L shl 20)
    return "${mb}M"
}
