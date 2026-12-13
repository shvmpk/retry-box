# Build stage: compile and package the application with the project's Maven wrapper.
FROM eclipse-temurin:21-jdk AS build

WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q -DskipTests dependency:go-offline

COPY src/ src/
RUN ./mvnw -B -q -DskipTests package

# Runtime stage: a small non-root image with only the packaged application.
FROM eclipse-temurin:21-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --uid 10001 --home-dir /app --shell /usr/sbin/nologin retrybox

WORKDIR /app
COPY --from=build /workspace/target/retry-box-0.0.1-SNAPSHOT.jar app.jar
RUN chown retrybox:retrybox app.jar

USER retrybox
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
