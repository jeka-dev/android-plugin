ip link set lo up
export ANDROID_AVD_HOME=/tmp/avd ANDROID_SDK_ROOT=$ANDROID_HOME HOME=/root; mkdir -p $ANDROID_AVD_HOME
PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
if [ $1 = jeka ]; then
mkdir -p $ANDROID_AVD_HOME/t.avd
cat > $ANDROID_AVD_HOME/t.avd/config.ini <<'C'
avd.ini.encoding=UTF-8
AvdId=t
avd.ini.displayname=t
image.sysdir.1=system-images/android-36/default/x86_64/
tag.id=default
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.ramSize=2048
disk.dataPartition.size=6G
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.keyboard=yes
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
PlayStore.enabled=false
C
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-36\n' $ANDROID_AVD_HOME/t.avd > $ANDROID_AVD_HOME/t.ini
else echo no | $ANDROID_HOME/cmdline-tools/latest/bin/avdmanager create avd -n t -k 'system-images;android-36;default;x86_64'; fi
echo "=== config"; sort $ANDROID_AVD_HOME/t.avd/config.ini
boot(){ emulator -avd t -port 5554 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect $1 > /tmp/emu.log 2>&1 &
 for i in $(seq 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done; echo "booted after $i"; }
look(){ echo "--- $1"; adb shell 'ip -4 addr | grep "inet "; ip route; cmd wifi status | sed -n 1,5p | cut -c1-120; dumpsys connectivity | grep -m1 "Active default"'; }
for n in 1 2 3; do echo "=== boot $n"; boot -no-snapshot-save; look "at boot"; sleep 20; look "+20 s"; sleep 30; look "+50 s"
 adb shell 'settings get global mobile_data; getprop | grep -iE "gsm.sim.state|operator.alpha|ncore|ro.boot.qemu.*(net|wifi|radio)"; dumpsys wifi | grep -iE "NoInternetAccess|validatedInternet|numNoInternet" | sort | uniq -c | head -5 | cut -c1-300'
 if [ $n = 3 ]; then adb shell cmd wifi connect-network AndroidWifi open; sleep 5; look "after connect-network"; sleep 40; look "+45 s"; fi
 adb emu kill; sleep 6; done
grep -iE 'modem|netsim|wifi|radio' /tmp/emu.log | head; diff <(sort $ANDROID_AVD_HOME/t.avd/hardware-qemu.ini) /dev/null | cut -c3- 
