# OSS Scanner build for Kestra (https://github.com/kestra-io/kestra).
# Stage 1 only provides the published release artifacts: the Kestra executable jar and the bundled plugins.
# Stage 2 is Temurin JDK 25 with those artifacts copied in. `kestra-app start` runs a local server (see threat_model.md),
# plus the source at /src, compiled with every dependency cached so the scan can run `./gradlew --offline <task>` without
# a network. The artifacts track the develop branch, which is what is scanned. The UI (ui/) is left as source only.
FROM kestra/kestra:develop AS kestra

FROM eclipse-temurin:25-jdk-noble
ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    GRADLE_USER_HOME=/root/.gradle
RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl git unzip zip bash procps \
    && rm -rf /var/lib/apt/lists/*

# Same user layout as the published image (uid/gid 1000).
RUN userdel -r ubuntu 2>/dev/null || true; \
    groupadd -g 1000 kestra && useradd -u 1000 -g 1000 -m kestra
COPY --from=kestra --chown=kestra:kestra /app /app
COPY --from=kestra /usr/local/bin/docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh

# scanner contract: the checkout lives inside the image, at /src
COPY . /src
WORKDIR /src
RUN install -m 0755 /src/.oss-scanner/bin/kestra-app /usr/local/bin/kestra-app

# Init script that resolves every resolvable configuration so /root/.gradle holds everything an offline run needs.
RUN mkdir -p /opt/oss-scanner && printf '%s\n' \
      'allprojects { p ->' \
      '    p.tasks.register("ossScannerResolve") {' \
      '        notCompatibleWithConfigurationCache("resolves configurations at execution time")' \
      '        doLast {' \
      '            p.configurations.matching { it.canBeResolved }.each { c ->' \
      '                try { c.files } catch (Throwable t) { println("WARNING: ${p.path}:${c.name}: ${t.message}") }' \
      '            }' \
      '        }' \
      '    }' \
      '}' > /opt/oss-scanner/resolve.gradle

# Compile main and test sources of every module, then fetch every dependency. A failing step fails the build.
RUN ./gradlew --no-daemon --console=plain classes testClasses \
    && ./gradlew --no-daemon --console=plain -I /opt/oss-scanner/resolve.gradle ossScannerResolve

# The scan runs without a network: force every later Gradle invocation offline.
RUN mkdir -p /root/.gradle/init.d && printf '%s\n' \
      '// Added by the OSS Scanner image: the scan runs without a network.' \
      'gradle.startParameter.offline = true' > /root/.gradle/init.d/oss-scanner-offline.gradle

# Cheap test run to show the image works offline. A failing test does not abort the build.
RUN ./gradlew --no-daemon --console=plain --offline :core:test --tests 'io.kestra.core.utils.*' \
    || echo "WARNING: :core:test reported failures"
