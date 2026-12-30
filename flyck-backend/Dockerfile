# Multi-stage production build for Flyck Backend (Java 21 / Spring Boot 4.2)
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

COPY mvnw .
COPY .mvn .mvn
COPY pom.xml .
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY src src
RUN ./mvnw -B package -DskipTests

FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S flyck && adduser -S -G flyck flyck
WORKDIR /app

COPY --from=build --chown=flyck:flyck /app/target/*.jar /app/app.jar
RUN mkdir -p /app/uploads && chown -R flyck:flyck /app/uploads

USER flyck
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/api/v1/health || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
