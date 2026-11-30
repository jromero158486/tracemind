# syntax=docker/dockerfile:1
# Static React build served by unprivileged nginx, which also reverse-proxies read-only /api/v1/* to console-api.
FROM node:24-alpine AS build
WORKDIR /console
COPY console/package.json console/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY console/ ./
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.29-alpine
COPY deploy/console/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /console/dist /usr/share/nginx/html
EXPOSE 8080
