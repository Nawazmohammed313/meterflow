# meterflow — multi-stage build: compile with Maven, run on a slim JRE.
# Requires Java 21. No secrets are baked into the image.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S meterflow && adduser -S meterflow -G meterflow
COPY --from=build /app/target/meterflow-*.jar app.jar
USER meterflow
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --retries=10 \
  CMD wget -qO- http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
