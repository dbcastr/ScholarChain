# ScholarChain services image. Owner: build-engineer.
# Built by `sbt dockerLocal`, which stages the services assembly jar as app.jar in the build
# context and tags the image with the Git commit SHA (suffix -dirty for uncommitted trees).
# The base image must equal Versions.javaRuntimeImage (checked by checkBuildPolicy).
# Requires BuildKit (the default `docker build` builder since Docker Engine 23): the deployment
# configuration comes from the named build context `deploy-config`, which `sbt dockerLocal` maps to
# infra/config (project/DeployConfig.scala, buildContextArgs).
FROM eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd

ARG GIT_SHA=unknown
LABEL org.opencontainers.image.title="scholarchain-services" \
      org.opencontainers.image.revision="${GIT_SHA}"

# Fixed non-root identity; the application files stay owned by root and read-only to the app.
# The ECS pipeline task definitions use coreutils `timeout` from PATH as their entry point
# (infra/terraform/compute.tf); the build fails here if the base image ever drops it.
# The configuration directory is created here (root, 0755) because a directory that COPY creates
# implicitly receives the COPY's --chmod=0444, which drops its search bit and hides the file from
# uid 10001 (observed with BuildKit in Docker Engine 29.9.1).
RUN command -v timeout \
 && groupadd --system --gid 10001 scholarchain \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --home-dir /nonexistent \
      --shell /usr/sbin/nologin scholarchain \
 && mkdir -p /opt/scholarchain/config

WORKDIR /opt/scholarchain
COPY app.jar /opt/scholarchain/app.jar

# Deployment configuration (decision D1): a byte-identical copy of the committed
# infra/config/scholarchain-config-course.yaml (owner infra-engineer), taken directly from the
# `deploy-config` build context, never copied into packaging/. Root-owned and mode 0444, so uid 10001
# can read it but not write it. SCHOLARCHAIN_CONFIG_FILE of every ECS task definition names this
# path. checkDeployConfig (part of `sbt check`) verifies this instruction and that the file loads
# with core's ConfigLoader.
COPY --from=deploy-config --chmod=0444 scholarchain-config-course.yaml /opt/scholarchain/config/scholarchain-config.yaml

# Percentage-based heap sizing relative to the container memory limit (ECS task memory).
ENV JAVA_TOOL_OPTIONS="-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

USER 10001:10001

# One image serves every microservice: the ECS task definition supplies the main class
# (for example `scholarchain.services.QueryApiMain`) as the container command.
ENTRYPOINT ["java", "-cp", "/opt/scholarchain/app.jar"]
