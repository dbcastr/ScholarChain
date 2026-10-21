# ScholarChain services image. Owner: build-engineer.
# Built by `sbt dockerLocal`, which stages the services assembly jar as app.jar in the build
# context and tags the image with the Git commit SHA (suffix -dirty for uncommitted trees).
# The base image must equal Versions.javaRuntimeImage (checked by checkBuildPolicy).
FROM eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd

ARG GIT_SHA=unknown
LABEL org.opencontainers.image.title="scholarchain-services" \
      org.opencontainers.image.revision="${GIT_SHA}"

# Fixed non-root identity; the application files stay owned by root and read-only to the app.
RUN groupadd --system --gid 10001 scholarchain \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --home-dir /nonexistent \
      --shell /usr/sbin/nologin scholarchain

WORKDIR /opt/scholarchain
COPY app.jar /opt/scholarchain/app.jar

# Percentage-based heap sizing relative to the container memory limit (ECS task memory).
ENV JAVA_TOOL_OPTIONS="-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

USER 10001:10001

# One image serves every microservice: the ECS task definition supplies the main class
# (for example `scholarchain.services.QueryApiMain`) as the container command.
ENTRYPOINT ["java", "-cp", "/opt/scholarchain/app.jar"]
