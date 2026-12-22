FROM docker.io/library/eclipse-temurin:25-jdk
ARG JAR
COPY ${JAR} /app/app.jar
EXPOSE 8080
ENTRYPOINT exec java $JAVA_OPTS -jar /app/app.jar
