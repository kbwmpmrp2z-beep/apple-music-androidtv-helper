#!/bin/zsh
# Spustí na TV pomocníka pro tah prstem (TouchServer) – po každém restartu TV, když šipky v Apple Music
# zase posouvají po celých stránkách. Na TV musí být zapnuté ADB; potom ho zase vypnout.
TV=${1:?použití: touch-start.sh <IP televize>}
adb connect $TV:5555 >/dev/null
A(){ adb -s $TV:5555 "$@"; }
A shell pkill -f home.ovladac.tv.TouchServer
A shell 'CLASSPATH=$(pm path home.ovladac.tv | cut -d: -f2) setsid app_process / home.ovladac.tv.TouchServer > /data/local/tmp/touch.log 2>&1 < /dev/null &'
sleep 2
A shell cat /data/local/tmp/touch.log
