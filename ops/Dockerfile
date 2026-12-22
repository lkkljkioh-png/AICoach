FROM docker:cli AS cli
FROM eclipse-temurin:25-jre-alpine AS runtime
RUN apk upgrade --no-cache
WORKDIR /srv
USER 10001:10001
ENTRYPOINT ["java","-XX:MaxRAMPercentage=55","-jar","app.jar"]

FROM runtime AS worker
COPY --from=cli /usr/local/bin/docker /usr/local/bin/docker
COPY backend/judge-worker/build/libs/judge-worker.jar app.jar
ENV AICOACH_ENV=prod

FROM runtime AS api
COPY backend/build/libs/backend-*.jar app.jar
ENV SPRING_PROFILES_ACTIVE=prod

FROM nginx:stable-alpine AS web
RUN apk upgrade --no-cache
COPY frontend/dist/ /usr/share/nginx/html/
COPY ops/nginx.conf /etc/nginx/nginx.conf
USER nginx
ENTRYPOINT ["nginx","-g","daemon off;"]
