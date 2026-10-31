package io.github.universalprogressions.nexus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.universalprogressions.nexus.ui.theme.NexusTheme

/**
 * 唯一的 Activity。
 *
 * 所有屏幕切换都在 Compose 内部（[NexusAppRoot]），
 * 不引入多 Activity 或 Fragment —— 状态与导航都在一处，好排查。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            NexusTheme {
                NexusAppRoot()
            }
        }
    }
}
