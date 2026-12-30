# syntax=docker/dockerfile:1

# ---------- Build Stage ----------
FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /app

# 先拷贝 pom.xml 并下载依赖，利用 Docker 层缓存
COPY pom.xml .
RUN mvn dependency:go-offline -B

# 再拷贝源码并打包，跳过测试（测试在本地/CI 跑）
COPY src ./src
RUN mvn clean package -DskipTests -B

# ---------- Runtime Stage ----------
# 用 glibc 的 Debian 系 JRE，而不是 Alpine：
# BGE 模型的 ONNX Runtime 原生库依赖 libstdc++.so.6 / glibc，
# Alpine 默认不提供，会在启动时抛 UnsatisfiedLinkError。
FROM eclipse-temurin:21-jre
WORKDIR /app

COPY --from=build /app/target/product-audit-agent-1.0.0-SNAPSHOT.jar app.jar

EXPOSE 8080

# Debian 系镜像不一定预装 wget，用 curl 更稳
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD curl -f http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-Xms512m", "-Xmx1024m", "-jar", "app.jar"]