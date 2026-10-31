package io.github.universalprogressions.nexus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.importflow.ImportScreen
import io.github.universalprogressions.nexus.importflow.ImportViewModel
import io.github.universalprogressions.nexus.selfcheck.AndroidSelfCheckDriver
import io.github.universalprogressions.nexus.selfcheck.FirstLaunchStore
import io.github.universalprogressions.nexus.selfcheck.SelfCheckScreen
import io.github.universalprogressions.nexus.selfcheck.SelfCheckViewModel
import io.github.universalprogressions.nexus.ui.theme.NexusTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            NexusTheme {
                val app = applicationContext
                val firstLaunch = remember { FirstLaunchStore(app) }

                // 自检只在真正的首次启动（或上次自检没通过）时才跑
                var selfCheckDone by rememberSaveable {
                    mutableStateOf(firstLaunch.isSelfCheckDone())
                }

                if (!selfCheckDone) {
                    val vm: SelfCheckViewModel = viewModel {
                        SelfCheckViewModel(AndroidSelfCheckDriver(app, firstLaunch))
                    }
                    SelfCheckScreen(vm = vm, onPassed = { selfCheckDone = true })
                } else {
                    val vm: ImportViewModel = viewModel {
                        ImportViewModel(
                            browser = AppGraph.browser(),
                            importer = AppGraph.importer(app),
                        )
                    }
                    ResumeEffect { vm.refreshPermission() }
                    ImportScreen(vm)
                }
            }
        }
    }
}

/**
 * 组件回到前台时执行一次 [onResume]。
 *
 * 用于权限检查：用户可能在系统设置里开了权限再切回来，
 * 这时界面必须刷新，否则会一直停在「需要权限」。
 */
@Composable
private fun ResumeEffect(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
