FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache tzdata curl && \
    cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone

RUN addgroup -S appgroup && adduser -S appuser -G appgroup && \
    mkdir -p /app/data && chown -R appuser:appgroup /app

WORKDIR /app

# Spring Boot 分层镜像：依赖层（~70.7MB）几乎不变，业务层（~300KB）独立成最顶层；
# 直接使用 --chown 避免 RUN chown -R 产生双倍 142MB 镜像层膨胀。
COPY --chown=appuser:appgroup target/layers/dependencies/ ./
COPY --chown=appuser:appgroup target/layers/spring-boot-loader/ ./
COPY --chown=appuser:appgroup target/layers/snapshot-dependencies/ ./
COPY --chown=appuser:appgroup target/layers/application/ ./

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD curl -f http://localhost:8080/api/v1/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Dfile.encoding=UTF-8 org.springframework.boot.loader.launch.JarLauncher"]
