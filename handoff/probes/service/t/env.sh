export W=/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service
export C=/tmp/claude-1000/s/723638907577/scratchpad/bin/capped
export JX="java --enable-native-access=ALL-UNNAMED -Xmx1g -cp $W/build/run/classes:$W/build/run/lib/* MainKt"
export NX="$W/build/bin/linuxX64/releaseExecutable/trial.kexe"
cd $W; set -f
