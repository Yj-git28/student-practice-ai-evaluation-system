# 后端应用镜像：JDK 17 + Spring Boot fat jar
FROM eclipse-temurin:17-jre-jammy

LABEL maintainer="Group10SE" \
      description="大学生软件实训教学AI检查评价系统 后端"

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS="-Xms512m -Xmx1g"

WORKDIR /app

# app.jar 由项目根目录 backend/target/backend-0.0.1-SNAPSHOT.jar 复制而来
COPY app.jar /app/app.jar

EXPOSE 8080

# 用 bash 的 /dev/tcp 探活，避免依赖额外工具
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=10 \
  CMD bash -c 'echo > /dev/tcp/127.0.0.1/8080' 2>/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
