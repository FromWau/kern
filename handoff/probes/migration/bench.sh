#!/bin/zsh
R=/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/migration
J=/home/fromml/.local/share/gradle/jdks/eclipse_adoptium-25-amd64-linux.2/bin/java
mkdir -p $R/work/bench; cd $R/work/bench; unset _JAVA_OPTIONS
for r in 1 2; do for m in $@; do
P=com.fromwau.kern.logger.slf4j.KernServiceProvider; [[ $m == logback* ]] && P=ch.qos.logback.classic.spi.LogbackServiceProvider
timeout 58 /tmp/claude-1000/s/723638907577/scratchpad/bin/capped 3 $J -Dslf4j.provider=$P --enable-native-access=ALL-UNNAMED -Xmx1g -cp "$(cat $R/cp.txt)" Bench $m 2>err-$m.txt || { echo "$m FAILED $?"; head -5 err-$m.txt }
done; done
