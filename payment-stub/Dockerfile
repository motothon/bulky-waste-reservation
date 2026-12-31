# syntax=docker/dockerfile:1
# リポジトリ直下をビルドコンテキストにする: docker build -f payment-stub/Dockerfile .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY app/pom.xml app/pom.xml
COPY payment-stub/pom.xml payment-stub/pom.xml
COPY payment-stub/src payment-stub/src
RUN --mount=type=cache,target=/root/.m2 \
    chmod +x mvnw && \
    ./mvnw -B -q -pl payment-stub -am package -DskipTests -Dspotless.check.skip=true -Djacoco.skip=true

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home stub
WORKDIR /app
COPY --from=build /src/payment-stub/target/payment-stub.jar app.jar
USER stub
EXPOSE 8090
# 実行用のイメージには curl が無いため、bash の /dev/tcp で /actuator/health を確かめる
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=12 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8090 && printf 'GET /actuator/health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
