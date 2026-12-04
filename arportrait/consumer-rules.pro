# ar-portrait 的 Activity 由清单直接拉起，R8 不能裁掉入口类与其回调。
-keep class com.dimerry.artrack.** { *; }
