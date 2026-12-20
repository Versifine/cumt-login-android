# 保留行号与源文件名以便排查异常堆栈
-keepattributes SourceFile,LineNumberTable

# Manifest 组件（AAPT2 已自动保留，显式声明以防裁剪误伤）
-keep class com.versi.cumtlogin.MainActivity { *; }
-keep class com.versi.cumtlogin.CampusWatcherService { *; }
-keep class com.versi.cumtlogin.CampusTileService { *; }
-keep class com.versi.cumtlogin.CampusWifiJobService { *; }
-keep class com.versi.cumtlogin.NetworkTriggerReceiver { *; }
-keep class com.versi.cumtlogin.ReviveReceiver { *; }
-keep class com.versi.cumtlogin.BootAndUpdateReceiver { *; }
