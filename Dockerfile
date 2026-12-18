FROM ubuntu:22.04

ENV SPRING_PROFILES_ACTIVE=server
ENV TZ=Asia/Shanghai

EXPOSE 2222/tcp

RUN apt-get update && \
     apt-get install -y --no-install-recommends openjdk-17-jre vim wget curl net-tools language-pack-zh-hans tzdata && \
     ln -fs /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
     echo "Asia/Shanghai" > /etc/timezone && \
     apt-get autoremove -y && \
     apt-get clean -y && \
     rm -rf /var/lib/apt/lists/*

COPY /target/*.jar /app/
COPY ./src/main/resources/application-server.yml /app/config/
COPY ./docker-start.sh /app/

WORKDIR /app
CMD ["sh", "docker-start.sh"]