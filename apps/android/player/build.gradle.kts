plugins {
    id("dvplayer.android.library")
}

android {
    namespace = "com.dvplayer.player"
    testOptions {
        // MediaSessionController 守卫单测走 Robolectric（ShadowNotificationManager
        // 观察通知的挂出 / 移除），需要合并后的 Android 资源。
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
