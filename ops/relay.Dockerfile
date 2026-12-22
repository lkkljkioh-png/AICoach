FROM alpine:3.24
RUN apk upgrade --no-cache && apk add --no-cache stunnel
COPY relay.sh /relay.sh
USER 10001:10001
ENTRYPOINT ["sh","/relay.sh"]
