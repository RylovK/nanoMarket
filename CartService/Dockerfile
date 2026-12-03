FROM eclipse-temurin:25-jre

WORKDIR /app

COPY target/cart-service*.jar app.jar
COPY src/main/resources/application.yml /app/config/


EXPOSE 8082

ENTRYPOINT ["java", "-jar", "app.jar"]
