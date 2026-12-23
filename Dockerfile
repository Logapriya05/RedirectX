# One image serves both the API and the React dashboard (same origin: no CORS, one free service).

# 1) Build the dashboard
FROM node:22-alpine AS web
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# 2) Build the Spring Boot jar with the dashboard bundled as static files
FROM eclipse-temurin:25-jdk AS app
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -q -B dependency:go-offline
COPY src/ src/
COPY --from=web /web/dist/ src/main/resources/static/
RUN ./mvnw -q -B package -DskipTests

# 3) Small runtime image
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 app
COPY --from=app /src/target/redirectx-*.jar app.jar
USER app
# Sized for a 512 MB free instance: heap capped at ~60% of the container, the rest is
# metaspace, threads and off-heap. SerialGC has the smallest footprint on 0.1 CPU.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k" \
    SPRING_PROFILES_ACTIVE=prod
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
