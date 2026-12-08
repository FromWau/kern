# One image per matrix entry: BASE sets the C library, JDK_IMAGE the JDK build copied onto it.
ARG BASE
ARG JDK_IMAGE
FROM ${JDK_IMAGE} AS jdk

FROM ${BASE}
ARG JDK_HOME=/opt/java/openjdk
COPY --from=jdk ${JDK_HOME} /opt/kern-jdk
ENV JAVA_HOME=/opt/kern-jdk PATH=/opt/kern-jdk/bin:$PATH LANG=C.UTF-8
COPY install-test-tools.sh /tmp/
RUN sh /tmp/install-test-tools.sh && rm /tmp/install-test-tools.sh
# Not root: kern's permission tests expect EACCES, which root never sees.
ARG UID=1000
RUN grep -q "^[^:]*:[^:]*:${UID}:" /etc/passwd || useradd -m -u "${UID}" kern 2>/dev/null || adduser -D -u "${UID}" kern
USER ${UID}
