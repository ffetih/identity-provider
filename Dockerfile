# syntax=docker/dockerfile:1
# identity-provider facade image (ADR-0012).
# The jar is built and tested outside Docker, by `./mvnw package` locally or the CI build job,
# so the image holds exactly the jar that passed the tests and the build needs no Maven Central.
# Stage 1 splits the jar into Spring Boot layers; stage 2 runs them on a JRE as a non-root user.

FROM eclipse-temurin:25-jre AS layers
WORKDIR /workspace
COPY target/identity-provider-*.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /app
# Least to most frequently changing, so a code change rebuilds only the last layer.
COPY --from=layers /workspace/extracted/dependencies/ ./
COPY --from=layers /workspace/extracted/spring-boot-loader/ ./
COPY --from=layers /workspace/extracted/snapshot-dependencies/ ./
COPY --from=layers /workspace/extracted/application/ ./
USER app
# 8080 application, 9000 management: health and metrics (ADR-0017)
EXPOSE 8080 9000
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "application.jar"]
