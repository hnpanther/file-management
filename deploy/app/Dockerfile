# Multi-stage build for file-management (Java 25, Spring Boot fat jar).
# Build context is the repository root (see deploy/app/compose.yaml):
#
#   docker build -f deploy/app/Dockerfile -t file-management/app:latest .

# --- Build stage ------------------------------------------------------------------------------
FROM eclipse-temurin:25-jdk AS build

WORKDIR /workspace

# Copy Maven wrapper and POM first so dependency downloads stay cached across source edits.
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw \
    && ./mvnw -B dependency:go-offline

COPY src src
RUN ./mvnw -B package -DskipTests

# --- Runtime stage ----------------------------------------------------------------------------
FROM eclipse-temurin:25-jre

RUN apt-get update \
    && apt-get install --yes --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 1001 filemgmt \
    && useradd --system --uid 1001 --gid filemgmt --home-dir /opt/file-management --shell /usr/sbin/nologin filemgmt \
    && mkdir -p /opt/file-management/files /opt/file-management/logs /opt/file-management/upload-tmp \
    && chown -R filemgmt:filemgmt /opt/file-management

WORKDIR /opt/file-management

COPY --from=build --chown=filemgmt:filemgmt /workspace/target/file-management.jar /opt/file-management/file-management.jar

ENV JAVA_OPTS="-Xms256m -Xmx1g -Dfile.encoding=UTF-8" \
    SPRING_PROFILES_ACTIVE=prod \
    FILEMANAGEMENT_PORT=8122 \
    FILEMANAGEMENT_BASE_DIR=/opt/file-management/files/ \
    FILEMANAGEMENT_LOG_PATH=/opt/file-management/logs \
    FILEMANAGEMENT_UPLOAD_TEMP_DIR=/opt/file-management/upload-tmp \
    FILEMANAGEMENT_TIME_ZONE=Asia/Tehran

USER filemgmt

EXPOSE 8122

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /opt/file-management/file-management.jar"]
