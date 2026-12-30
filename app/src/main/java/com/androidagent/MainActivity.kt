package com.androidagent

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.androidagent.ui.chat.ChatScreen
import com.androidagent.ui.settings.SettingsScreen
import com.androidagent.ui.theme.AndroidAgentTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 启用沉浸式状态栏（内容延伸到状态栏和导航栏下方）
        enableEdgeToEdge()

        // 申请运行时权限（通知 / 传感器计步）
        requestRuntimePermissions()

        setContent {
            // 固定浅色主题：状态栏与导航栏图标都强制深色（系统处于深色模式时也要覆盖 enableEdgeToEdge 的默认值）
            val view = LocalView.current
            SideEffect {
                val insets = WindowCompat.getInsetsController(window, view)
                insets.isAppearanceLightStatusBars = true
                insets.isAppearanceLightNavigationBars = true
            }

            AndroidAgentTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    NavHost(
                        navController = navController,
                        startDestination = "chat",
                        // 进入设置：设置页从右侧滑入；聊天页原地淡出（不横移，避免主界面残影）
                        enterTransition = {
                            slideInHorizontally(
                                animationSpec = tween(260, easing = FastOutSlowInEasing),
                                initialOffsetX = { it / 2 },
                            ) + fadeIn(tween(260, delayMillis = 40))
                        },
                        exitTransition = { fadeOut(tween(160)) },
                        // 从设置返回：主界面从左侧被推回来，设置页向右滑走。
                        // 位移取半屏、且淡出走完得晚（80ms 后才开始），前段是纯推移，
                        // 观感比 1/4 + 220ms 淡出明显得多。
                        popEnterTransition = {
                            slideInHorizontally(
                                animationSpec = tween(280, easing = FastOutSlowInEasing),
                                initialOffsetX = { -it / 2 },
                            ) + fadeIn(tween(200, delayMillis = 60))
                        },
                        popExitTransition = {
                            slideOutHorizontally(
                                animationSpec = tween(280, easing = FastOutSlowInEasing),
                                targetOffsetX = { it / 2 },
                            ) + fadeOut(tween(180, delayMillis = 80))
                        },
                        // 手势返回（预测性返回）走的是另一条分支：NavHost 会忽略上面的 pop*，
                        // 改用库内置默认值 scaleOut(targetScale = 0.7f) + fadeIn(spring)，
                        // 在 Android 16+ 强制启用预测性返回后观感变成「设置页缩小淡出」。
                        // 这里显式覆盖成与点按返回一致的推移淡出，保证两条路径观感统一。
                        predictivePopEnterTransition = { _ ->
                            slideInHorizontally(
                                animationSpec = tween(280, easing = FastOutSlowInEasing),
                                initialOffsetX = { -it / 2 },
                            ) + fadeIn(tween(200, delayMillis = 60))
                        },
                        predictivePopExitTransition = { _ ->
                            slideOutHorizontally(
                                animationSpec = tween(280, easing = FastOutSlowInEasing),
                                targetOffsetX = { it / 2 },
                            ) + fadeOut(tween(180, delayMillis = 80))
                        },
                    ) {
                        composable("chat") {
                            ChatScreen(
                                sessionId = "new",
                                onNavigateToSettings = {
                                    navController.navigate("settings")
                                }
                            )
                        }
                        composable("chat/{sessionId}") { backStackEntry ->
                            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: "new"
                            ChatScreen(
                                sessionId = sessionId,
                                onNavigateToSettings = {
                                    navController.navigate("settings")
                                }
                            )
                        }
                        composable("settings") {
                            SettingsScreen(
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * 申请启动时需要的运行时权限：
     * - POST_NOTIFICATIONS（Android 13+）：通知工具 / 前台服务
     * - ACTIVITY_RECOGNITION（Android 10+）：sensor skill 读计步器(19) / 步数检测(18)
     * - ACCESS_LOCAL_NETWORK（Android 17+）：访问内网设备（ssh / OpenViking / skill_hub）
     *
     * 已授予的自动跳过；用户拒绝后不再骚扰，需在系统设置里手动开启。
     */
    private fun requestRuntimePermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            // Build.VERSION_CODES 尚无 37 的常量，直接用数字
            if (Build.VERSION.SDK_INT >= SDK_LOCAL_NETWORK) {
                add(PERMISSION_ACCESS_LOCAL_NETWORK)
            }
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    companion object {
        /** Android 17（API 37）：访问局域网需要运行时权限。 */
        private const val SDK_LOCAL_NETWORK = 37

        /** 常量名在低版本 SDK 里不存在，故用字符串。 */
        private const val PERMISSION_ACCESS_LOCAL_NETWORK =
            "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
