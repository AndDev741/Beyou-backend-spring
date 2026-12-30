FROM maven:3.9-eclipse-temurin-25 AS base
WORKDIR /app
COPY pom.xml .
RUN mvn -q -DskipTests dependency:go-offline

FROM base AS dev
COPY . .
EXPOSE 8099
EXPOSE 9091
CMD ["mvn", "spring-boot:run"]

FROM base AS build
COPY . .
RUN mvn -DskipTests package

# One name for the JRE, because the AOT cache below only loads on the exact JRE that wrote it.
FROM eclipse-temurin:25-jre AS jre

# The jar unpacked into app.jar and lib/. The AOT cache needs plain jars on the classpath and
# cannot see the ones nested in a Spring Boot jar.
FROM jre AS app
COPY --from=build /app/target/*.jar /tmp/app.jar
RUN java -Djarmode=tools -jar /tmp/app.jar extract --destination /app
COPY docker/aot/cache.options /app/cache.options

# Runs the app once and stores its classes, linked, in /app/beyou.aot. That is about 100 MB less
# private memory and a start in half the time. See docker/aot/train.sh.
FROM jre AS aot
RUN apt-get update \
    && apt-get install -y --no-install-recommends postgresql python3 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=app /app /app
COPY docker/aot/train.sh docker/aot/train.py openapi.json /aot/
RUN bash /aot/train.sh

FROM jre AS runtime
WORKDIR /app
RUN useradd -ms /bin/bash appuser
RUN mkdir -p /data/uploads && chown appuser:appuser /data/uploads
COPY --from=app /app /app
COPY --from=aot /app/beyou.aot /app/beyou.aot
# AOTMode=on refuses to start on a cache it cannot use. The entrypoint leaves it out, so there
# a mismatch costs memory and the app still runs.
RUN java @/app/cache.options -XX:AOTMode=on -XX:+UseG1GC -cp /app/app.jar -version
USER appuser
EXPOSE 8099
EXPOSE 9091
ENTRYPOINT ["java", "@/app/cache.options", "-jar", "/app/app.jar"]
