#!/bin/sh
# Kiểm thử lớp giao thức ONVIF (không cần Android): biên dịch lõi + chạy với thiết bị ONVIF giả lập.
# Yêu cầu: JDK 11 trở lên và python3.
cd "$(dirname "$0")/.." || exit 1
OUT=$(mktemp -d)
if command -v javac >/dev/null 2>&1; then JAVAC="javac"; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
$JAVAC -Xlint:-options -d "$OUT" app/src/main/java/com/onvifviewer/onvif/*.java tools/SelfTest.java 2>&1 | grep -v '^Note' 
python3 tools/mock_onvif.py 60 > "$OUT/mock.log" 2>&1 &
MOCK=$!
sleep 1.5
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT" com.onvifviewer.onvif.SelfTest
RC=$?
kill $MOCK 2>/dev/null
exit $RC
