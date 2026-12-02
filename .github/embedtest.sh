#!/bin/bash
# Schnelltest eigener Player (neuere Android-TV-Version mit aktueller WebView)
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dumpsys package com.google.android.webview | grep -m1 versionName > shots/webview.txt
adb shell am start -n at.domi.tvlauncher/.MainActivity --ez fx_test true
sleep 8
adb shell settings put secure enabled_accessibility_services at.domi.tvlauncher/at.domi.tvlauncher.HomeWatcherService
adb shell settings put secure accessibility_enabled 1
sleep 5
shot() { adb exec-out screencap -p > "shots/$1.png"; }
adb logcat -c
# 1) Diagnose: Fehler stehen lassen, groß anzeigen (Demo-Video von YouTube, dann ein Song)
adb shell am broadcast -a at.domi.tvlauncher.TEST_OVERLAY --es title embed --ez nofallback true --es ids "M7lc1UVf-VE,hHgKJNqZapM"
sleep 14; shot 49_diag_small
adb shell input keyevent 82; sleep 1; adb shell input keyevent 82; sleep 3; shot 49b_diag_big
adb shell input keyevent 22; sleep 12; shot 49c_diag_song_big
adb shell input keyevent 82; sleep 2
adb shell am broadcast -a at.domi.tvlauncher.TEST_OVERLAY --es title stop; sleep 3
# 2) Normaler Ablauf
adb shell am broadcast -a at.domi.tvlauncher.TEST_OVERLAY --es title embed --es ids "hHgKJNqZapM,JFYYpxio08w,LVZ71Rqobdo,ejtqa0fo50s"
sleep 6; shot 50a_loading
sleep 9; shot 50_embed_a
adb shell am broadcast -a at.domi.tvlauncher.TEST_OVERLAY --es title log; sleep 2; shot 50b_log
sleep 10; shot 51_embed_b
adb shell input keyevent 23; sleep 2; shot 52_embed_pause
adb shell input keyevent 23; sleep 3
adb shell input keyevent 22; sleep 15; shot 53_embed_next
adb shell input keyevent 82; sleep 2; adb shell input keyevent 82; sleep 5; shot 54_embed_video
adb shell input keyevent 82; sleep 2; shot 55_embed_lyrics
adb shell input keyevent 4; sleep 3; shot 56_embed_back
adb shell run-as at.domi.tvlauncher cat files/shuffle.log > shots/shuffle.log 2>&1
adb logcat -d -s DomiTV:* AndroidRuntime:E > shots/logcat.txt
true
