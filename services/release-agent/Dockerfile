FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY services/release-agent/pom.xml services/release-agent/pom.xml
COPY packages/contracts/openapi packages/contracts/openapi
WORKDIR /workspace/services/release-agent
RUN mvn -q -B dependency:go-offline
COPY services/release-agent/src src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
# 健康检查依赖 curl;eclipse-temurin:21-jre 基础镜像默认不含 curl
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY --from=build /workspace/services/release-agent/target/release-agent-*.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]
