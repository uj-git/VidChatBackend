# syntax=docker/dockerfile:1

# ---- build: resolve dependencies in their own layer so source-only changes don't re-download them
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

# ---- runtime: JRE only, non-root
FROM eclipse-temurin:21-jre
RUN groupadd --system vidchat && useradd --system --gid vidchat --no-create-home vidchat
WORKDIR /app
COPY --from=build /build/target/VidChatBackend-1.0-SNAPSHOT.jar app.jar
USER vidchat
EXPOSE 8080
# size the heap from the container's memory limit rather than the host's
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
