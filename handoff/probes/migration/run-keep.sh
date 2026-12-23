#!/bin/zsh
# usage: run.sh mode task [jvm opts]
R=/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/migration
J=/home/fromml/.local/share/gradle/jdks/eclipse_adoptium-25-amd64-linux.2/bin/java
mkdir -p $R/work/$1-$2; cd $R/work/$1-$2; rm -rf logs count
P=(-Dslf4j.provider=com.fromwau.kern.logger.slf4j.KernServiceProvider --enable-native-access=ALL-UNNAMED); [[ $1 == old ]] && P=(-Dslf4j.provider=ch.qos.logback.classic.spi.LogbackServiceProvider -Dlogback.configurationFile=$R/logback-keep.xml)
unset _JAVA_OPTIONS
exec /tmp/claude-1000/s/723638907577/scratchpad/bin/capped 3 $J -Xmx1g -XX:+UseG1GC $P ${@:3} -cp "$(cat $R/cp.txt)" MainKt $1 $2 > out.txt 2> err.txt
